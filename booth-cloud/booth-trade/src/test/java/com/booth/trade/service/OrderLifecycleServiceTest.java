package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.trade.config.OrderProperties;
import com.booth.trade.entity.OrderStatusLog;
import com.booth.trade.entity.PaymentRecord;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.enums.OrderStatus;
import com.booth.trade.mapper.OrderStatusLogMapper;
import com.booth.trade.mapper.PaymentRecordMapper;
import com.booth.trade.mapper.TradeOrderItemMapper;
import com.booth.trade.mapper.TradeOrderMapper;
import com.booth.trade.support.OrderMq;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderLifecycleServiceTest {

    private TradeOrderMapper orderMapper;
    private OrderStatusLogMapper statusLogMapper;
    private PaymentRecordMapper paymentRecordMapper;
    private LocalMessageService localMessageService;
    private OrderLifecycleService service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), TradeOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), OrderStatusLog.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), PaymentRecord.class);

        orderMapper = mock(TradeOrderMapper.class);
        statusLogMapper = mock(OrderStatusLogMapper.class);
        paymentRecordMapper = mock(PaymentRecordMapper.class);
        localMessageService = mock(LocalMessageService.class);
        service = new OrderLifecycleService(
                orderMapper,
                mock(TradeOrderItemMapper.class),
                statusLogMapper,
                paymentRecordMapper,
                localMessageService,
                new OrderProperties(Duration.ofMinutes(30), Duration.ofDays(14)),
                mock(TransactionTemplate.class));
    }

    @Test
    void closeTimeoutAlsoClosesWaitPayPaymentRecord() {
        TradeOrder order = new TradeOrder();
        order.setId(100L);
        order.setOrderSn("ORD-TO-1");
        order.setStatus(OrderStatus.WAIT_PAY);
        when(orderMapper.selectOne(any())).thenReturn(order);
        when(orderMapper.update(isNull(), any())).thenReturn(1);

        service.closeTimeout("ORD-TO-1");

        ArgumentCaptor<LambdaUpdateWrapper<PaymentRecord>> payCaptor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(paymentRecordMapper).update(isNull(), payCaptor.capture());
        assertTrue(payCaptor.getValue().getSqlSet().contains("status="));
        verify(statusLogMapper).insert(any(OrderStatusLog.class));
        verify(localMessageService).save(eq(OrderMq.BIZ_CLOSED), eq("ORD-TO-1"),
                eq(OrderMq.EVENT_EXCHANGE), eq(OrderMq.RK_CLOSED), any(), eq(0L));
    }
}
