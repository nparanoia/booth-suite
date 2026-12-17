package com.booth.trade.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.booth.common.core.exception.BizException;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.service.OrderEventHandler;
import com.booth.trade.support.OrderMq;
import com.booth.trade.support.TradeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.retry.support.RetryTemplate;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class OrderMessageListenerTest {

    private OrderEventHandler handler;
    private SimpleMeterRegistry registry;
    private OrderMessageListener listener;

    @BeforeEach
    void setUp() {
        handler = mock(OrderEventHandler.class);
        registry = new SimpleMeterRegistry();
        listener = new OrderMessageListener(
                new ObjectMapper(),
                handler,
                new TradeMetrics(registry),
                RetryTemplate.builder().maxAttempts(3).noBackoff().notRetryOn(BizException.class).build());
    }

    @Test
    void transientFailureRetriesAndAcksWithoutDlq() throws Exception {
        doThrow(new RuntimeException("tmp")).doNothing().when(handler).onPaid("ORD-1");
        Channel channel = mock(Channel.class);
        Message msg = new Message("{\"orderSn\":\"ORD-1\"}".getBytes(StandardCharsets.UTF_8));

        listener.paid(msg, channel, 7L);

        verify(handler, times(2)).onPaid("ORD-1");
        verify(channel).basicAck(7L, false);
        verify(channel, never()).basicNack(7L, false, false);
    }

    @Test
    void persistentFailureNacksToDlqAndIncrementsMetric() throws Exception {
        doThrow(new RuntimeException("down")).when(handler).onPaid("ORD-2");
        Channel channel = mock(Channel.class);
        Message msg = new Message("{\"orderSn\":\"ORD-2\"}".getBytes(StandardCharsets.UTF_8));

        listener.paid(msg, channel, 8L);

        verify(handler, times(3)).onPaid("ORD-2");
        verify(channel).basicNack(8L, false, false);
        assertEquals(1.0, registry.counter("booth.mq.dlq", "queue", OrderMq.PAID_QUEUE).count());
    }

    @Test
    void bizExceptionIsNotRetriedAndGoesStraightToDlq() throws Exception {
        doThrow(new BizException(TradeErrorCode.ORDER_NOT_FOUND)).when(handler).onPaid("ORD-BIZ");
        Channel channel = mock(Channel.class);
        Message msg = new Message("{\"orderSn\":\"ORD-BIZ\"}".getBytes(StandardCharsets.UTF_8));

        listener.paid(msg, channel, 9L);

        verify(handler, times(1)).onPaid("ORD-BIZ");
        verify(channel).basicNack(9L, false, false);
        assertEquals(1.0, registry.counter("booth.mq.dlq", "queue", OrderMq.PAID_QUEUE).count());
    }
}
