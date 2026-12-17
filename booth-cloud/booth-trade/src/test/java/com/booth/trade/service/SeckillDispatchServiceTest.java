package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.trade.entity.SeckillOrder;
import com.booth.trade.mapper.SeckillOrderMapper;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.SeckillMq;
import com.booth.trade.support.SeckillOrderMessage;
import com.booth.trade.support.TradeMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeckillDispatchServiceTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private ZSetOperations<String, String> zsets;
    private RabbitTemplate rabbitTemplate;
    private SeckillReservationService reservationService;
    private SeckillOrderMapper seckillOrderMapper;
    private SimpleMeterRegistry meterRegistry;
    private SeckillDispatchService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), SeckillOrder.class);
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        zsets = mock(ZSetOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForZSet()).thenReturn(zsets);

        rabbitTemplate = mock(RabbitTemplate.class);
        reservationService = mock(SeckillReservationService.class);
        when(reservationService.ttlSeconds(anyLong())).thenReturn(3600L);
        seckillOrderMapper = mock(SeckillOrderMapper.class);
        meterRegistry = new SimpleMeterRegistry();
        service = new SeckillDispatchService(
                redis, new ObjectMapper(), rabbitTemplate, reservationService, new TradeMetrics(meterRegistry));
    }

    @Test
    void enqueueAndSendStoresPayloadAddsPendingAndPublishes() {
        SeckillOrderMessage msg = new SeckillOrderMessage("req-1", "SK1", 100L, 1L, 20L, 1, 3L);

        service.enqueueAndSend(msg);

        verify(values).set(eq(SeckillKeys.dispatchPayload("req-1")), anyString(), eq(Duration.ofSeconds(3600)));
        verify(zsets).add(eq(SeckillKeys.pendingDispatch()), eq("req-1"), anyDouble());
        verify(rabbitTemplate).send(eq(SeckillMq.EXCHANGE), eq(SeckillMq.ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void onConfirmRemovesOnAckAndReschedulesOnNack() {
        service.onConfirm("req-1", true, null);
        verify(zsets).remove(SeckillKeys.pendingDispatch(), "req-1");
        verify(redis).delete(SeckillKeys.dispatchAttempts("req-1"));

        service.onConfirm("req-2", false, "nack");
        verify(zsets).add(eq(SeckillKeys.pendingDispatch()), eq("req-2"), anyDouble());
    }

    @Test
    void onUnroutableAbortsAndReverts() throws Exception {
        SeckillOrderMessage msg = new SeckillOrderMessage("req-3", "SK3", 103L, 5L, 20L, 2, 3L);
        when(values.get(SeckillKeys.dispatchPayload("req-3")))
                .thenReturn(new ObjectMapper().writeValueAsString(msg));

        service.onUnroutable("req-3", "NO_ROUTE");

        verify(reservationService).abortAndRevert("req-3", 5L, 20L, 2);
        verify(reservationService).fail("req-3", "抢购消息无法路由");
    }

    @Test
    void retryDueDispatchesRetriesAndRevertsWhenAttemptsExhausted() throws Exception {
        SeckillOrderMessage msg = new SeckillOrderMessage("req-4", "SK4", 104L, 6L, 20L, 1, 3L);
        String json = new ObjectMapper().writeValueAsString(msg);
        when(zsets.rangeByScore(eq(SeckillKeys.pendingDispatch()), eq(0.0), anyDouble(), eq(0L), eq(50L)))
                .thenReturn(Set.of("req-4"));
        when(values.get(SeckillKeys.dispatchPayload("req-4"))).thenReturn(json);
        when(seckillOrderMapper.selectOne(any())).thenReturn(null);
        when(values.increment(SeckillKeys.dispatchAttempts("req-4"))).thenReturn(1L, 6L);

        service.retryDueDispatches(seckillOrderMapper);
        verify(rabbitTemplate).send(eq(SeckillMq.EXCHANGE), eq(SeckillMq.ROUTING_KEY),
                any(Message.class), any(CorrelationData.class));
        assertEquals(1.0, meterRegistry.counter("booth.local.message.retries").count());
        verify(reservationService, never()).abortAndRevert(anyString(), anyLong(), anyLong(), eq(1));

        service.retryDueDispatches(seckillOrderMapper);
        verify(reservationService).abortAndRevert("req-4", 6L, 20L, 1);
        verify(reservationService).fail("req-4", "抢购消息投递超时");
        assertEquals(1.0, meterRegistry.counter("booth.local.message.exhausted").count());
    }
}
