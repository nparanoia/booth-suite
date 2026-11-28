package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.common.core.exception.BizException;
import com.booth.common.core.security.RequestSigner;
import com.booth.trade.entity.PaymentRecord;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.enums.PaymentStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.PaymentRecordMapper;
import com.booth.trade.pay.AlipayGateway;
import com.booth.trade.pay.MockPaymentGateway;
import com.booth.trade.support.TradeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaymentServiceTest {

    private PaymentRecordMapper mapper;
    private OrderLifecycleService lifecycleService;
    private MockPaymentGateway mockGateway;
    private SimpleMeterRegistry meterRegistry;
    private PaymentService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), PaymentRecord.class);
        mapper = mock(PaymentRecordMapper.class);
        lifecycleService = mock(OrderLifecycleService.class);
        mockGateway = spy(new MockPaymentGateway());
        meterRegistry = new SimpleMeterRegistry();

        ObjectProvider<MockPaymentGateway> mockProvider = mock(ObjectProvider.class);
        when(mockProvider.getIfAvailable()).thenReturn(mockGateway);
        ObjectProvider<AlipayGateway> alipayProvider = mock(ObjectProvider.class);

        service = new PaymentService(
                mapper,
                lifecycleService,
                mockProvider,
                alipayProvider,
                mock(RequestSigner.class),
                mock(TransactionTemplate.class),
                new TradeMetrics(meterRegistry));
    }

    @Test
    void refundAfterCloseTransitionsAndInvokesGatewayOnce() {
        PaymentRecord record = new PaymentRecord();
        record.setId(1L);
        record.setOrderSn("ORD-CLOSE-1");
        record.setAmount(new BigDecimal("88.00"));
        record.setRefundAmount(BigDecimal.ZERO);
        record.setStatus(PaymentStatus.REFUND_REQUIRED);

        when(mapper.selectOne(any())).thenReturn(record);
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.refundAfterClose("ORD-CLOSE-1", 7L);

        verify(mockGateway).refund("ORD-CLOSE-1", "CLOSE-ORD-CLOSE-1", new BigDecimal("88.00"), "订单关闭后到账原路退款");
        assertEquals(1.0, meterRegistry.counter("booth.pay.refunded").count());
    }

    @Test
    void refundAfterCloseIsIdempotentAndRejectsInvalidStatuses() {
        PaymentRecord already = new PaymentRecord();
        already.setId(2L);
        already.setOrderSn("ORD-DONE");
        already.setStatus(PaymentStatus.REFUNDED);
        when(mapper.selectOne(any())).thenReturn(already);

        service.refundAfterClose("ORD-DONE", 7L);
        verify(mapper, never()).update(isNull(), any());

        PaymentRecord waitPay = new PaymentRecord();
        waitPay.setId(3L);
        waitPay.setOrderSn("ORD-WAIT");
        waitPay.setStatus(PaymentStatus.WAIT_PAY);
        when(mapper.selectOne(any())).thenReturn(waitPay);

        BizException ex = assertThrows(BizException.class, () -> service.refundAfterClose("ORD-WAIT", 7L));
        assertEquals(TradeErrorCode.PAY_REFUND_INVALID, ex.getErrorCode());
    }

    @Test
    void refundForReturnUpdatesAndInvokesGatewayAndGuardsOverRefund() {
        PaymentRecord paid = new PaymentRecord();
        paid.setId(10L);
        paid.setOrderSn("ORD-RET-1");
        paid.setAmount(new BigDecimal("100.00"));
        paid.setRefundAmount(BigDecimal.ZERO);
        paid.setStatus(PaymentStatus.SUCCESS);

        when(mapper.selectOne(any())).thenReturn(paid);
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.refundForReturn("ORD-RET-1", 101L, new BigDecimal("40.00"));

        ArgumentCaptor<LambdaUpdateWrapper<PaymentRecord>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertTrue(sqlSet.indexOf("status = CASE") < sqlSet.indexOf("refund_amount = refund_amount +"),
                "MySQL UPDATE SET 必须先判断旧 refund_amount 再累加，sqlSet=" + sqlSet);

        verify(mockGateway).refund("ORD-RET-1", "RET-101", new BigDecimal("40.00"), "售后退货退款#101");
        assertEquals(1.0, meterRegistry.counter("booth.pay.refunded").count());

        when(mapper.update(isNull(), any())).thenReturn(0);
        BizException over = assertThrows(BizException.class,
                () -> service.refundForReturn("ORD-RET-1", 102L, new BigDecimal("80.00")));
        assertEquals(TradeErrorCode.PAY_REFUND_INVALID, over.getErrorCode());
    }

    @Test
    void handleSuccessShortCircuitsForRefundedAndRefundRequired() {
        TradeOrder order = new TradeOrder();
        order.setOrderSn("ORD-FIN-1");
        order.setPayAmount(new BigDecimal("50.00"));
        when(lifecycleService.find("ORD-FIN-1")).thenReturn(order);

        for (PaymentStatus terminal : new PaymentStatus[]{PaymentStatus.REFUND_REQUIRED, PaymentStatus.REFUNDED}) {
            PaymentRecord record = new PaymentRecord();
            record.setId(30L);
            record.setOrderSn("ORD-FIN-1");
            record.setAmount(new BigDecimal("50.00"));
            record.setStatus(terminal);
            when(mapper.selectOne(any())).thenReturn(record);

            String result = service.handleSuccess("ORD-FIN-1", new BigDecimal("50.00"), "TRADE_SUCCESS", "ALI-1", 1);
            assertEquals("success", result);
        }

        verify(mapper, never()).update(isNull(), any());
        verify(lifecycleService, never()).markPaid(any(), anyInt());
    }

    @Test
    void refundForReturnSkipsGracefullyWhenRecordAbsent() {
        when(mapper.selectOne(any())).thenReturn(null);
        service.refundForReturn("ORD-SEED", 200L, new BigDecimal("10.00"));
        verify(mockGateway, never()).refund(any(), any(), any(), any());
    }
}
