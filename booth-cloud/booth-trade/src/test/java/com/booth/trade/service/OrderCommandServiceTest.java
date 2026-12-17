package com.booth.trade.service;

import com.booth.api.product.SkuInnerClient;
import com.booth.api.product.StockInnerClient;
import com.booth.api.product.dto.SkuInfoDTO;
import com.booth.api.user.IntegrationInnerClient;
import com.booth.api.user.MemberInnerClient;
import com.booth.api.user.dto.MemberAddressDTO;
import com.booth.api.user.dto.MemberBriefDTO;
import com.booth.common.core.exception.BizException;
import com.booth.common.core.result.Result;
import com.booth.trade.dto.OrderSkuRequest;
import com.booth.trade.dto.OrderSubmitRequest;
import com.booth.trade.enums.OrderSource;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.CartItemMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OrderCommandServiceTest {

    private CartItemMapper cartItemMapper;
    private SkuInnerClient skuInnerClient;
    private StockInnerClient stockInnerClient;
    private MemberInnerClient memberInnerClient;
    private IntegrationInnerClient integrationInnerClient;
    private CouponService couponService;
    private OrderStoreService orderStoreService;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> valueOps;
    private OrderCommandService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        cartItemMapper = mock(CartItemMapper.class);
        skuInnerClient = mock(SkuInnerClient.class);
        stockInnerClient = mock(StockInnerClient.class);
        memberInnerClient = mock(MemberInnerClient.class);
        integrationInnerClient = mock(IntegrationInnerClient.class);
        couponService = mock(CouponService.class);
        orderStoreService = mock(OrderStoreService.class);
        redis = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        service = new OrderCommandService(cartItemMapper, skuInnerClient, stockInnerClient,
                memberInnerClient, integrationInnerClient, couponService, orderStoreService, redis);
    }

    @Test
    void submitHappyPathExecutesForwardPipeline() {
        stubBaseData(1000);
        when(couponService.lockForOrder(eq(1L), eq(88L), anyString(), anyList()))
                .thenReturn(new CouponService.CouponSelection(new BigDecimal("10.00"), null));
        when(integrationInnerClient.deduct(eq(1L), any())).thenReturn(Result.ok());
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());

        String orderSn = service.submit(1L, request(88L, 200));

        assertNotNull(orderSn);
        InOrder order = inOrder(couponService, integrationInnerClient, stockInnerClient, orderStoreService);
        order.verify(couponService).lockForOrder(eq(1L), eq(88L), eq(orderSn), anyList());
        order.verify(integrationInnerClient).deduct(eq(1L), any());
        order.verify(stockInnerClient).lock(any());
        order.verify(orderStoreService).save(any(), anyList(), anyList());
        verify(stockInnerClient, never()).release(any());
        verify(integrationInnerClient, never()).refund(any(), any());
        verify(couponService, never()).unlock(anyString());
    }

    @Test
    void duplicateSubmitTokenRejectedWithoutRemoteCalls() {
        when(valueOps.getAndDelete("booth:order:token:1:tok-1")).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> service.submit(1L, request(88L, 200)));

        assertEquals(TradeErrorCode.ORDER_TOKEN_INVALID.code(), ex.getErrorCode().code());
        verifyNoInteractions(memberInnerClient, skuInnerClient, stockInnerClient, integrationInnerClient, couponService, orderStoreService);
    }

    @Test
    void storeSaveFailureCompensatesInReverseOrder() {
        stubBaseData(1000);
        when(couponService.lockForOrder(eq(1L), eq(88L), anyString(), anyList()))
                .thenReturn(new CouponService.CouponSelection(new BigDecimal("10.00"), null));
        when(integrationInnerClient.deduct(eq(1L), any())).thenReturn(Result.ok());
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());
        when(stockInnerClient.release(any())).thenReturn(Result.ok());
        when(integrationInnerClient.refund(eq(1L), any())).thenReturn(Result.ok());
        doThrow(new RuntimeException("db down")).when(orderStoreService).save(any(), anyList(), anyList());

        assertThrows(RuntimeException.class, () -> service.submit(1L, request(88L, 200)));

        InOrder comp = inOrder(stockInnerClient, integrationInnerClient, couponService);
        comp.verify(stockInnerClient).release(any());
        comp.verify(integrationInnerClient).refund(eq(1L), any());
        comp.verify(couponService).unlock(anyString());
    }

    @Test
    void stockLockFailureStillCompensatesStockPointsAndCoupon() {
        stubBaseData(1000);
        when(couponService.lockForOrder(eq(1L), eq(88L), anyString(), anyList()))
                .thenReturn(new CouponService.CouponSelection(new BigDecimal("10.00"), null));
        when(integrationInnerClient.deduct(eq(1L), any())).thenReturn(Result.ok());
        when(stockInnerClient.lock(any())).thenThrow(new RuntimeException("timeout"));
        when(stockInnerClient.release(any())).thenReturn(Result.ok());
        when(integrationInnerClient.refund(eq(1L), any())).thenReturn(Result.ok());

        assertThrows(RuntimeException.class, () -> service.submit(1L, request(88L, 200)));

        verify(stockInnerClient).release(any());
        verify(integrationInnerClient).refund(eq(1L), any());
        verify(couponService).unlock(anyString());
    }

    @Test
    void pointDeductFailureCompensatesPointsAndCouponWithoutReleasingStock() {
        stubBaseData(1000);
        when(couponService.lockForOrder(eq(1L), eq(88L), anyString(), anyList()))
                .thenReturn(new CouponService.CouponSelection(new BigDecimal("10.00"), null));
        when(integrationInnerClient.deduct(eq(1L), any())).thenThrow(new RuntimeException("rpc error"));
        when(integrationInnerClient.refund(eq(1L), any())).thenReturn(Result.ok());

        assertThrows(RuntimeException.class, () -> service.submit(1L, request(88L, 200)));

        verify(stockInnerClient, never()).release(any());
        verify(integrationInnerClient).refund(eq(1L), any());
        verify(couponService).unlock(anyString());
    }

    @Test
    void stockReleaseFailureDoesNotAbortPointAndCouponCompensation() {
        stubBaseData(1000);
        when(couponService.lockForOrder(eq(1L), eq(88L), anyString(), anyList()))
                .thenReturn(new CouponService.CouponSelection(new BigDecimal("10.00"), null));
        when(integrationInnerClient.deduct(eq(1L), any())).thenReturn(Result.ok());
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());
        doThrow(new RuntimeException("db down")).when(orderStoreService).save(any(), anyList(), anyList());
        when(stockInnerClient.release(any())).thenThrow(new RuntimeException("product down"));
        when(integrationInnerClient.refund(eq(1L), any())).thenReturn(Result.ok());

        assertThrows(RuntimeException.class, () -> service.submit(1L, request(88L, 200)));

        verify(integrationInnerClient).refund(eq(1L), any());
        verify(couponService).unlock(anyString());
    }

    private void stubBaseData(int integration) {
        when(valueOps.getAndDelete("booth:order:token:1:tok-1")).thenReturn("1");
        when(memberInnerClient.getBrief(1L))
                .thenReturn(Result.ok(new MemberBriefDTO(1L, "alice", "Alice", true, integration)));
        when(memberInnerClient.getAddress(1L, 2L))
                .thenReturn(Result.ok(new MemberAddressDTO(2L, "张三", "13800138000",
                        "上海", "上海市", "浦东新区", "示例路1号", "200120")));
        when(skuInnerClient.listByIds(anyList()))
                .thenReturn(Result.ok(List.of(new SkuInfoDTO(
                        101L, 10L, "SKU101", "测试马克杯", "pic.png", List.of(),
                        new BigDecimal("100.00"), 50, true, 5L, "Booth", 10))));
    }

    private static OrderSubmitRequest request(Long memberCouponId, Integer useIntegration) {
        return new OrderSubmitRequest(
                OrderSource.DIRECT,
                List.of(new OrderSkuRequest(101L, 1)),
                2L,
                memberCouponId,
                useIntegration,
                "note",
                "tok-1"
        );
    }
}
