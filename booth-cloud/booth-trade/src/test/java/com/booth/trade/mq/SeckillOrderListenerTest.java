package com.booth.trade.mq;

import com.booth.common.core.exception.BizException;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.service.SeckillPlaceService;
import com.booth.trade.support.SeckillMq;
import com.booth.trade.support.SeckillOrderMessage;
import com.booth.trade.support.TradeMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.retry.support.RetryTemplate;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class SeckillOrderListenerTest {

    private SeckillPlaceService placeService;
    private SimpleMeterRegistry registry;
    private SeckillOrderListener listener;
    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        placeService = mock(SeckillPlaceService.class);
        registry = new SimpleMeterRegistry();
        mapper = new ObjectMapper();
        listener = new SeckillOrderListener(
                mapper,
                placeService,
                new TradeMetrics(registry),
                RetryTemplate.builder()
                        .maxAttempts(3)
                        .noBackoff()
                        .notRetryOn(BizException.class)
                        .build());
    }

    @Test
    void persistentSystemFailureCompensatesBeforeDlqNack() throws Exception {
        SeckillOrderMessage payload = new SeckillOrderMessage("req-1", "SK1", 10L, 1L, 20L, 1, 3L);
        doThrow(new RuntimeException("db deadlock")).when(placeService).handle(any());
        Channel channel = mock(Channel.class);
        Message msg = new Message(mapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));

        listener.onOrder(msg, channel, 5L);

        verify(placeService, times(3)).handle(payload);
        verify(placeService).compensateDeadLetter(eq(payload), anyString());
        verify(channel).basicNack(5L, false, false);
        assertEquals(1.0, registry.counter("booth.mq.dlq", "queue", SeckillMq.QUEUE).count());
    }

    @Test
    void bizExceptionIsNotRetriedAndStillRunsDeadLetterCompensation() throws Exception {
        SeckillOrderMessage payload = new SeckillOrderMessage("req-2", "SK2", 11L, 1L, 20L, 1, 3L);
        doThrow(new BizException(TradeErrorCode.SECKILL_SOLD_OUT)).when(placeService).handle(any());
        Channel channel = mock(Channel.class);
        Message msg = new Message(mapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));

        listener.onOrder(msg, channel, 6L);

        verify(placeService, times(1)).handle(payload);
        verify(placeService).compensateDeadLetter(eq(payload), anyString());
        verify(channel).basicNack(6L, false, false);
    }
}
