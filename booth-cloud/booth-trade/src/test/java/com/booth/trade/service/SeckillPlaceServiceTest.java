package com.booth.trade.service;

import com.booth.api.product.SkuInnerClient;
import com.booth.api.product.StockInnerClient;
import com.booth.api.product.dto.SkuInfoDTO;
import com.booth.api.user.MemberInnerClient;
import com.booth.api.user.dto.MemberAddressDTO;
import com.booth.api.user.dto.MemberBriefDTO;
import com.booth.common.core.exception.BizException;
import com.booth.common.core.result.Result;
import com.booth.trade.entity.SeckillActivity;
import com.booth.trade.entity.SeckillOrder;
import com.booth.trade.entity.SeckillSku;
import com.booth.trade.enums.ReleaseStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.SeckillOrderMapper;
import com.booth.trade.support.SeckillOrderMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeckillPlaceServiceTest {

    private SeckillAdminService adminService;
    private SeckillOrderStore orderStore;
    private SeckillOrderMapper seckillOrderMapper;
    private SeckillReservationService reservationService;
    private MemberInnerClient memberInnerClient;
    private SkuInnerClient skuInnerClient;
    private StockInnerClient stockInnerClient;
    private SeckillPlaceService service;

    @BeforeEach
    void setUp() {
        adminService = mock(SeckillAdminService.class);
        orderStore = mock(SeckillOrderStore.class);
        seckillOrderMapper = mock(SeckillOrderMapper.class);
        reservationService = mock(SeckillReservationService.class);
        memberInnerClient = mock(MemberInnerClient.class);
        skuInnerClient = mock(SkuInnerClient.class);
        stockInnerClient = mock(StockInnerClient.class);
        service = new SeckillPlaceService(adminService, orderStore, seckillOrderMapper,
                reservationService, memberInnerClient, skuInnerClient, stockInnerClient);
    }

    @Test
    void happyPathLocksStockSavesOrderAndReleasesPlacingLock() {
        stubValidContext();
        when(seckillOrderMapper.selectOne(any())).thenReturn(null, null, null);
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());
        when(reservationService.aborted("req-1")).thenReturn(false);

        service.handle(msg());

        verify(reservationService).holdPlacing("req-1");
        verify(stockInnerClient).lock(any());
        verify(orderStore).save(any(), any(), any(), any(), any());
        verify(reservationService).succeed("req-1", "SK2026112801");
        verify(reservationService).endPlacing("req-1");
    }

    @Test
    void alreadyCompletedInRedisSkipsImmediately() {
        when(reservationService.status("req-1")).thenReturn(SeckillReservationService.SUCCESS);

        service.handle(msg());

        verifyNoInteractions(stockInnerClient, orderStore);
    }

    @Test
    void existingOrderInDbMarksSuccessWithoutLockingStock() {
        when(reservationService.status("req-1")).thenReturn(SeckillReservationService.QUEUED);
        when(seckillOrderMapper.selectOne(any())).thenReturn(new SeckillOrder());

        service.handle(msg());

        verify(reservationService).succeed("req-1", "SK2026112801");
        verifyNoInteractions(stockInnerClient, orderStore);
    }

    @Test
    void abortedAfterStockLockReleasesPhysicalStockAndRevertsRedis() {
        stubValidContext();
        when(seckillOrderMapper.selectOne(any())).thenReturn(null);
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());
        when(stockInnerClient.release(any())).thenReturn(Result.ok());
        when(reservationService.aborted("req-1")).thenReturn(false, true);

        service.handle(msg());

        verify(stockInnerClient).release(any());
        verify(reservationService).revertRequest("req-1", 10L, 20L, 1);
        verify(reservationService).fail("req-1", "抢购请求已放弃");
        verify(orderStore, never()).save(any(), any(), any(), any(), any());
        verify(reservationService).endPlacing("req-1");
    }

    @Test
    void bizExceptionAfterStockLockReleasesPhysicalStockAndFails() {
        stubValidContext();
        when(seckillOrderMapper.selectOne(any())).thenReturn(null);
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());
        when(stockInnerClient.release(any())).thenReturn(Result.ok());
        doThrow(new BizException(TradeErrorCode.SECKILL_SOLD_OUT))
                .when(orderStore).save(any(), any(), any(), any(), any());

        service.handle(msg());

        verify(stockInnerClient).release(any());
        verify(reservationService).revertRequest("req-1", 10L, 20L, 1);
        verify(reservationService).fail("req-1", TradeErrorCode.SECKILL_SOLD_OUT.message());
        verify(reservationService).endPlacing("req-1");
    }

    @Test
    void duplicateKeyWhenOrderAlreadySavedMarksSuccessWithoutReleasingStock() {
        stubValidContext();
        when(seckillOrderMapper.selectOne(any()))
                .thenReturn(null)
                .thenReturn(null)
                .thenReturn(new SeckillOrder());
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());
        doThrow(new DuplicateKeyException("uk_order_sn"))
                .when(orderStore).save(any(), any(), any(), any(), any());

        service.handle(msg());

        verify(reservationService).succeed("req-1", "SK2026112801");
        verify(stockInnerClient, never()).release(any());
        verify(reservationService, never()).revertRequest(any(), any(Long.class), any(Long.class), any(Integer.class));
        verify(reservationService).endPlacing("req-1");
    }

    @Test
    void duplicateKeyForActiveMemberOrderReleasesStockAndFails() {
        stubValidContext();
        when(seckillOrderMapper.selectOne(any())).thenReturn(null);
        when(stockInnerClient.lock(any())).thenReturn(Result.ok());
        when(stockInnerClient.release(any())).thenReturn(Result.ok());
        doThrow(new DuplicateKeyException("uk_sku_member"))
                .when(orderStore).save(any(), any(), any(), any(), any());

        service.handle(msg());

        verify(stockInnerClient).release(any());
        verify(reservationService).revertRequest("req-1", 10L, 20L, 1);
        verify(reservationService).fail("req-1", "已经有一笔未关闭的秒杀订单");
        verify(reservationService).endPlacing("req-1");
    }

    @Test
    void compensateDeadLetterReleasesAndRevertsWhenOrderAbsent() {
        stubValidContext();
        when(seckillOrderMapper.selectOne(any())).thenReturn(null);
        when(stockInnerClient.release(any())).thenReturn(Result.ok());

        service.compensateDeadLetter(msg(), "系统繁忙，下单未完成，请重试");

        verify(reservationService).markAborted("req-1", 20L);
        verify(stockInnerClient).release(any());
        verify(reservationService).revertRequest("req-1", 10L, 20L, 1);
        verify(reservationService).fail("req-1", "系统繁忙，下单未完成，请重试");
    }

    @Test
    void compensateDeadLetterMarksSuccessWhenOrderAlreadyCommitted() {
        when(seckillOrderMapper.selectOne(any())).thenReturn(new SeckillOrder());

        service.compensateDeadLetter(msg(), "系统繁忙，下单未完成，请重试");

        verify(reservationService).succeed("req-1", "SK2026112801");
        verify(stockInnerClient, never()).release(any());
        verify(reservationService, never()).revertRequest(any(), any(Long.class), any(Long.class), any(Integer.class));
    }

    private void stubValidContext() {
        when(reservationService.status("req-1")).thenReturn(SeckillReservationService.QUEUED);
        SeckillSku sku = new SeckillSku();
        sku.setId(20L);
        sku.setActivityId(1L);
        sku.setSkuId(200L);
        sku.setPerLimit(2);
        sku.setSeckillPrice(new BigDecimal("19.90"));
        when(adminService.requireSku(20L)).thenReturn(sku);
        SeckillActivity activity = new SeckillActivity();
        activity.setId(1L);
        activity.setStatus(ReleaseStatus.RELEASED);
        when(adminService.requireActivity(1L)).thenReturn(activity);
        when(skuInnerClient.listByIds(List.of(200L))).thenReturn(Result.ok(List.of(new SkuInfoDTO(
                200L, 2L, "SK200", "秒杀商品", "pic", List.of(),
                new BigDecimal("99.00"), 10, true, 5L, "Booth", 5))));
        when(memberInnerClient.getBrief(10L))
                .thenReturn(Result.ok(new MemberBriefDTO(10L, "bob", "Bob", true, 0)));
        when(memberInnerClient.getAddress(10L, 3L))
                .thenReturn(Result.ok(new MemberAddressDTO(3L, "李四", "13900139000",
                        "北京", "北京市", "朝阳区", "测试路8号", "100020")));
    }

    private static SeckillOrderMessage msg() {
        return new SeckillOrderMessage("req-1", "SK2026112801", 999L, 10L, 20L, 1, 3L);
    }
}
