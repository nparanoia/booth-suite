package com.booth.search.mq;

import com.booth.search.service.CanalSyncService;
import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.retry.support.RetryTemplate;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class CanalProductListenerTest {

    private CanalSyncService syncService;
    private SimpleMeterRegistry registry;
    private CanalProductListener listener;

    @BeforeEach
    void setUp() {
        syncService = mock(CanalSyncService.class);
        registry = new SimpleMeterRegistry();
        listener = new CanalProductListener(
                syncService,
                registry,
                RetryTemplate.builder()
                        .maxAttempts(3)
                        .noBackoff()
                        .notRetryOn(IllegalArgumentException.class)
                        .build());
    }

    @Test
    void transientFailureRetriesAndAcksWhenRecovered() throws Exception {
        doThrow(new RuntimeException("es timeout")).doNothing().when(syncService).accept("{\"table\":\"product\"}");
        Channel channel = mock(Channel.class);
        Message msg = msg("{\"table\":\"product\"}", 1L);

        listener.onMessage(msg, channel);

        verify(syncService, times(2)).accept("{\"table\":\"product\"}");
        verify(channel).basicAck(1L, false);
        verify(channel, never()).basicNack(1L, false, false);
        assertEquals(0.0, registry.counter("booth.search.canal.dlq").count());
    }

    @Test
    void persistentFailureNacksToDlqAndIncrementsMetric() throws Exception {
        doThrow(new RuntimeException("es down")).when(syncService).accept("{\"table\":\"product\"}");
        Channel channel = mock(Channel.class);
        Message msg = msg("{\"table\":\"product\"}", 2L);

        listener.onMessage(msg, channel);

        verify(syncService, times(3)).accept("{\"table\":\"product\"}");
        verify(channel).basicNack(2L, false, false);
        assertEquals(1.0, registry.counter("booth.search.canal.dlq").count());
    }

    @Test
    void invalidPayloadIsNotRetriedAndNacksToDlq() throws Exception {
        doThrow(new IllegalArgumentException("bad json")).when(syncService).accept("bad");
        Channel channel = mock(Channel.class);
        Message msg = msg("bad", 3L);

        listener.onMessage(msg, channel);

        verify(syncService, times(1)).accept("bad");
        verify(channel).basicNack(3L, false, false);
        assertEquals(1.0, registry.counter("booth.search.canal.dlq").count());
    }

    private static Message msg(String body, long tag) {
        MessageProperties props = new MessageProperties();
        props.setDeliveryTag(tag);
        return new Message(body.getBytes(StandardCharsets.UTF_8), props);
    }
}
