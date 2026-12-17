package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.common.core.exception.BizException;
import com.booth.common.core.security.RequestSigner;
import com.booth.trade.entity.PaymentRecord;
import com.booth.trade.entity.PaymentRefundRecord;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.enums.OrderStatus;
import com.booth.trade.enums.PaymentStatus;
import com.booth.trade.enums.RefundStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.PaymentRecordMapper;
import com.booth.trade.mapper.PaymentRefundRecordMapper;
import com.booth.trade.pay.AlipayGateway;
import com.booth.trade.pay.MockPaymentGateway;
import com.booth.trade.support.TradeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaymentServiceTest {

    private PaymentRecordMapper mapper;
    private PaymentRefundRecordMapper refundMapper;
    private OrderLifecycleService lifecycleService;
    private MockPaymentGateway mockGateway;
    private AlipayGateway alipayGateway;
    private ObjectProvider<MockPaymentGateway> mockProvider;
    private ObjectProvider<AlipayGateway> alipayProvider;
    private SimpleMeterRegistry meterRegistry;
    private PaymentService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), PaymentRecord.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), PaymentRefundRecord.class);

        mapper = mock(PaymentRecordMapper.class);
        refundMapper = mock(PaymentRefundRecordMapper.class);
        lifecycleService = mock(OrderLifecycleService.class);
        mockGateway = spy(new MockPaymentGateway());
        alipayGateway = mock(AlipayGateway.class);
        meterRegistry = new SimpleMeterRegistry();

        mockProvider = mock(ObjectProvider.class);
        when(mockProvider.getIfAvailable()).thenReturn(mockGateway);
        alipayProvider = mock(ObjectProvider.class);

        TransactionTemplate txTemplate = mock(TransactionTemplate.class);
        when(txTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });
        doAnswer(inv -> {
            Consumer<TransactionStatus> cb = inv.getArgument(0);
            cb.accept(mock(TransactionStatus.class));
            return null;
        }).when(txTemplate).executeWithoutResult(any());

        service = new PaymentService(
                mapper,
                refundMapper,
                lifecycleService,
                mockProvider,
                alipayProvider,
                mock(RequestSigner.class),
                txTemplate,
                new TradeMetrics(meterRegistry));
    }

    @Test
    void handleSuccessUsesForUpdateAndMarksRefundRequiredWhenClosedOrRaced() {
        TradeOrder closedOrder = new TradeOrder();
        closedOrder.setOrderSn("ORD-CLOSED-1");
        closedOrder.setPayAmount(new BigDecimal("50.00"));
        closedOrder.setStatus(OrderStatus.CLOSED);
        when(lifecycleService.findForUpdate("ORD-CLOSED-1")).thenReturn(closedOrder);

        PaymentRecord closedRecord = new PaymentRecord();
        closedRecord.setId(21L);
        closedRecord.setOrderSn("ORD-CLOSED-1");
        closedRecord.setAmount(new BigDecimal("50.00"));
        closedRecord.setStatus(PaymentStatus.CLOSED);
        when(mapper.selectOne(any())).thenReturn(closedRecord);
        when(mapper.update(isNull(), any())).thenReturn(1);

        assertEquals("success", service.handleSuccess("ORD-CLOSED-1", new BigDecimal("50.00"), "TRADE_SUCCESS", "ALI-1", 1));
        assertEquals(1.0, meterRegistry.counter("booth.pay.after.close").count());
        verify(lifecycleService, never()).markPaid(anyString(), anyInt());

        TradeOrder waitPay = new TradeOrder();
        waitPay.setOrderSn("ORD-RACE-1");
        waitPay.setPayAmount(new BigDecimal("60.00"));
        waitPay.setStatus(OrderStatus.WAIT_PAY);
        TradeOrder racedClosed = new TradeOrder();
        racedClosed.setOrderSn("ORD-RACE-1");
        racedClosed.setPayAmount(new BigDecimal("60.00"));
        racedClosed.setStatus(OrderStatus.CLOSED);
        when(lifecycleService.findForUpdate("ORD-RACE-1")).thenReturn(waitPay);
        when(lifecycleService.markPaid("ORD-RACE-1", 1)).thenReturn(false);
        when(lifecycleService.requireForUpdate("ORD-RACE-1")).thenReturn(racedClosed);

        PaymentRecord waitRecord = new PaymentRecord();
        waitRecord.setId(22L);
        waitRecord.setOrderSn("ORD-RACE-1");
        waitRecord.setAmount(new BigDecimal("60.00"));
        waitRecord.setStatus(PaymentStatus.WAIT_PAY);
        when(mapper.selectOne(any())).thenReturn(waitRecord);

        assertEquals("success", service.handleSuccess("ORD-RACE-1", new BigDecimal("60.00"), "TRADE_SUCCESS", "ALI-2", 1));
        verify(lifecycleService).requireForUpdate("ORD-RACE-1");
        assertEquals(2.0, meterRegistry.counter("booth.pay.after.close").count());
    }

    @Test
    void refundAfterCloseCreatesLedgerCallsGatewayAndConfirms() {
        PaymentRecord record = new PaymentRecord();
        record.setId(1L);
        record.setOrderSn("ORD-CLOSE-1");
        record.setAmount(new BigDecimal("88.00"));
        record.setRefundAmount(BigDecimal.ZERO);
        record.setStatus(PaymentStatus.REFUND_REQUIRED);

        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-CLOSE-1", PaymentService.PAY_TYPE_ALIPAY)).thenReturn(record);
        when(refundMapper.selectByRefundNoForUpdate("CLOSE-ORD-CLOSE-1")).thenReturn(null);
        when(refundMapper.update(isNull(), any())).thenReturn(1);
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.refundAfterClose("ORD-CLOSE-1", 7L);

        InOrder order = inOrder(refundMapper, mockGateway, mapper);
        order.verify(refundMapper).insert(argThat((PaymentRefundRecord row) ->
                "CLOSE-ORD-CLOSE-1".equals(row.getRefundNo())
                        && row.getStatus() == RefundStatus.PROCESSING
                        && new BigDecimal("88.00").compareTo(row.getAmount()) == 0));
        order.verify(mockGateway).refund("ORD-CLOSE-1", "CLOSE-ORD-CLOSE-1", new BigDecimal("88.00"), "订单关闭后到账原路退款");
        order.verify(refundMapper).update(isNull(), any());
        order.verify(mapper).update(isNull(), any());
        assertEquals(1.0, meterRegistry.counter("booth.pay.refunded").count());
    }

    @Test
    void refundAfterCloseIsIdempotentAndHandlesProcessingAndFailures() {
        PaymentRecord record = new PaymentRecord();
        record.setId(2L);
        record.setOrderSn("ORD-DONE");
        record.setAmount(new BigDecimal("50.00"));
        record.setStatus(PaymentStatus.REFUNDED);

        PaymentRefundRecord done = new PaymentRefundRecord();
        done.setId(100L);
        done.setRefundNo("CLOSE-ORD-DONE");
        done.setStatus(RefundStatus.SUCCESS);
        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-DONE", 1)).thenReturn(record);
        when(refundMapper.selectByRefundNoForUpdate("CLOSE-ORD-DONE")).thenReturn(done);

        service.refundAfterClose("ORD-DONE", 7L);
        verify(mockGateway, never()).refund(any(), any(), any(), any());

        PaymentRefundRecord freshProcessing = new PaymentRefundRecord();
        freshProcessing.setId(101L);
        freshProcessing.setRefundNo("CLOSE-ORD-ING");
        freshProcessing.setAmount(new BigDecimal("50.00"));
        freshProcessing.setStatus(RefundStatus.PROCESSING);
        freshProcessing.setUpdateTime(LocalDateTime.now());
        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-ING", 1)).thenReturn(record);
        when(refundMapper.selectByRefundNoForUpdate("CLOSE-ORD-ING")).thenReturn(freshProcessing);

        BizException inProgress = assertThrows(BizException.class, () -> service.refundAfterClose("ORD-ING", 7L));
        assertEquals(TradeErrorCode.PAY_REFUND_IN_PROGRESS, inProgress.getErrorCode());

        PaymentRefundRecord staleProcessing = new PaymentRefundRecord();
        staleProcessing.setId(102L);
        staleProcessing.setRefundNo("CLOSE-ORD-STALE");
        staleProcessing.setAmount(new BigDecimal("50.00"));
        staleProcessing.setStatus(RefundStatus.PROCESSING);
        staleProcessing.setUpdateTime(LocalDateTime.now().minusSeconds(60));
        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-STALE", 1)).thenReturn(record);
        when(refundMapper.selectByRefundNoForUpdate("CLOSE-ORD-STALE")).thenReturn(staleProcessing);
        when(refundMapper.update(isNull(), any())).thenReturn(1);
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.refundAfterClose("ORD-STALE", 7L);
        verify(mockGateway).refund("ORD-STALE", "CLOSE-ORD-STALE", new BigDecimal("50.00"), "订单关闭后到账原路退款");

        PaymentRecord waitPay = new PaymentRecord();
        waitPay.setId(3L);
        waitPay.setOrderSn("ORD-WAIT");
        waitPay.setStatus(PaymentStatus.WAIT_PAY);
        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-WAIT", 1)).thenReturn(waitPay);
        when(refundMapper.selectByRefundNoForUpdate("CLOSE-ORD-WAIT")).thenReturn(null);

        BizException invalid = assertThrows(BizException.class, () -> service.refundAfterClose("ORD-WAIT", 7L));
        assertEquals(TradeErrorCode.PAY_REFUND_INVALID, invalid.getErrorCode());
    }

    @Test
    void refundMarksFailedOnDefiniteErrorAndKeepsProcessingOnUncertainError() {
        PaymentRecord record = new PaymentRecord();
        record.setId(5L);
        record.setOrderSn("ORD-ERR");
        record.setAmount(new BigDecimal("30.00"));
        record.setRefundAmount(BigDecimal.ZERO);
        record.setStatus(PaymentStatus.REFUND_REQUIRED);
        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-ERR", 1)).thenReturn(record);
        when(refundMapper.selectByRefundNoForUpdate("CLOSE-ORD-ERR")).thenReturn(null);

        doThrow(new BizException(TradeErrorCode.PAY_REFUND_FAILED, "余额不足"))
                .doThrow(new BizException(TradeErrorCode.PAY_REFUND_UNCERTAIN))
                .when(mockGateway).refund(any(), any(), any(), any());

        BizException fail = assertThrows(BizException.class, () -> service.refundAfterClose("ORD-ERR", 7L));
        assertEquals(TradeErrorCode.PAY_REFUND_FAILED, fail.getErrorCode());

        ArgumentCaptor<LambdaUpdateWrapper<PaymentRefundRecord>> failCaptor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(refundMapper).update(isNull(), failCaptor.capture());
        assertTrue(failCaptor.getValue().getSqlSet().contains("status"));

        BizException uncertain = assertThrows(BizException.class, () -> service.refundAfterClose("ORD-ERR", 7L));
        assertEquals(TradeErrorCode.PAY_REFUND_UNCERTAIN, uncertain.getErrorCode());

        ArgumentCaptor<LambdaUpdateWrapper<PaymentRefundRecord>> uncertainCaptor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(refundMapper, times(2)).update(isNull(), uncertainCaptor.capture());
        String secondSet = uncertainCaptor.getAllValues().get(1).getSqlSet();
        assertTrue(!secondSet.contains("status="), "结果未明时不应该转成 FAILED，sqlSet=" + secondSet);
    }

    @Test
    void refundForReturnUpdatesAndInvokesGatewayAndGuardsOverRefund() {
        PaymentRecord paid = new PaymentRecord();
        paid.setId(10L);
        paid.setOrderSn("ORD-RET-1");
        paid.setAmount(new BigDecimal("100.00"));
        paid.setRefundAmount(BigDecimal.ZERO);
        paid.setStatus(PaymentStatus.SUCCESS);

        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-RET-1", 1)).thenReturn(paid);
        when(refundMapper.selectByRefundNoForUpdate("RET-101")).thenReturn(null);
        when(refundMapper.sumProcessingAmount(10L)).thenReturn(new BigDecimal("20.00"));
        when(refundMapper.update(isNull(), any())).thenReturn(1);
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.refundForReturn("ORD-RET-1", 101L, new BigDecimal("40.00"), 9L);

        ArgumentCaptor<LambdaUpdateWrapper<PaymentRecord>> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(mapper).update(isNull(), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        assertTrue(sqlSet.indexOf("status = CASE") < sqlSet.indexOf("refund_amount = refund_amount +"),
                "MySQL UPDATE SET 必须先判断旧 refund_amount 再累加，sqlSet=" + sqlSet);

        verify(mockGateway).refund("ORD-RET-1", "RET-101", new BigDecimal("40.00"), "售后退货退款#101");
        assertEquals(1.0, meterRegistry.counter("booth.pay.refunded").count());

        // 已退0 + 处理中20 + 本次85 > 100，应直接拒绝且不调渠道
        when(refundMapper.selectByRefundNoForUpdate("RET-102")).thenReturn(null);
        BizException over = assertThrows(BizException.class,
                () -> service.refundForReturn("ORD-RET-1", 102L, new BigDecimal("85.00"), 9L));
        assertEquals(TradeErrorCode.PAY_REFUND_INVALID, over.getErrorCode());
        verify(mockGateway, times(1)).refund(any(), any(), any(), any());
    }

    @Test
    void refundForReturnRejectsWhenPaymentRecordAbsent() {
        when(mapper.selectByOrderSnAndPayTypeForUpdate("ORD-SEED", 1)).thenReturn(null);
        BizException ex = assertThrows(BizException.class,
                () -> service.refundForReturn("ORD-SEED", 200L, new BigDecimal("10.00")));
        assertEquals(TradeErrorCode.PAY_REFUND_INVALID, ex.getErrorCode());
        verify(mockGateway, never()).refund(any(), any(), any(), any());
    }

    @Test
    void handleSuccessShortCircuitsForRefundedAndRefundRequired() {
        TradeOrder order = new TradeOrder();
        order.setOrderSn("ORD-FIN-1");
        order.setPayAmount(new BigDecimal("50.00"));
        when(lifecycleService.findForUpdate("ORD-FIN-1")).thenReturn(order);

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
    void queryPendingCursorPaginatesAndClosesStaleWaitPayRecords() {
        when(mockProvider.getIfAvailable()).thenReturn(null);
        when(alipayProvider.getIfAvailable()).thenReturn(alipayGateway);

        List<PaymentRecord> batch1 = new ArrayList<>();
        for (long i = 1; i <= 50; i++) {
            PaymentRecord r = new PaymentRecord();
            r.setId(i);
            r.setOrderSn("ORD-OLD-" + i);
            r.setStatus(PaymentStatus.WAIT_PAY);
            batch1.add(r);
            when(alipayGateway.query("ORD-OLD-" + i)).thenReturn(Optional.empty());
            TradeOrder closed = new TradeOrder();
            closed.setOrderSn("ORD-OLD-" + i);
            closed.setStatus(OrderStatus.CLOSED);
            when(lifecycleService.find("ORD-OLD-" + i)).thenReturn(closed);
        }

        PaymentRecord paidPending = new PaymentRecord();
        paidPending.setId(51L);
        paidPending.setOrderSn("ORD-LATE-51");
        paidPending.setAmount(new BigDecimal("99.00"));
        paidPending.setStatus(PaymentStatus.WAIT_PAY);
        when(alipayGateway.query("ORD-LATE-51"))
                .thenReturn(Optional.of(new AlipayGateway.QueriedPay("TRADE_SUCCESS", new BigDecimal("99.00"), "ALI-51")));

        TradeOrder openOrder = new TradeOrder();
        openOrder.setOrderSn("ORD-LATE-51");
        openOrder.setPayAmount(new BigDecimal("99.00"));
        openOrder.setStatus(OrderStatus.WAIT_PAY);
        when(lifecycleService.findForUpdate("ORD-LATE-51")).thenReturn(openOrder);
        when(mapper.selectOne(any())).thenReturn(paidPending);
        when(lifecycleService.markPaid("ORD-LATE-51", 1)).thenReturn(true);

        when(mapper.selectList(any())).thenReturn(batch1, List.of(paidPending));

        service.queryPending();

        verify(mapper, times(2)).selectList(any());
        verify(lifecycleService).markPaid("ORD-LATE-51", 1);
    }
}
