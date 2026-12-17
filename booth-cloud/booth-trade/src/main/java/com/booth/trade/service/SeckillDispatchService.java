package com.booth.trade.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.booth.trade.entity.SeckillOrder;
import com.booth.trade.mapper.SeckillOrderMapper;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.SeckillMq;
import com.booth.trade.support.SeckillOrderMessage;
import com.booth.trade.support.TradeMetrics;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;

/**
 * 秒杀热路径异步投递：完全在 Redis 中暂存待确认状态与载荷，避免同步写 MySQL LocalMessage 与阻塞等待 Confirm。
 * 收到 Broker ACK 后清理待投递索引；NACK 或超时未确认由后台定时任务指数退避重投或兜底归还。
 */
@Slf4j
@Service
public class SeckillDispatchService {

    static final long INITIAL_RETRY_GRACE_MS = 5_000L;
    static final long NACK_RETRY_DELAY_MS = 2_000L;
    static final int MAX_DISPATCH_ATTEMPTS = 5;

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final RabbitTemplate rabbitTemplate;
    private final SeckillReservationService reservationService;
    private final TradeMetrics tradeMetrics;

    public SeckillDispatchService(StringRedisTemplate redis,
                                  ObjectMapper objectMapper,
                                  @Lazy RabbitTemplate rabbitTemplate,
                                  SeckillReservationService reservationService,
                                  TradeMetrics tradeMetrics) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.rabbitTemplate = rabbitTemplate;
        this.reservationService = reservationService;
        this.tradeMetrics = tradeMetrics;
    }

    public void enqueueAndSend(SeckillOrderMessage message) {
        String requestId = message.requestId();
        String payload = toJson(message);
        Duration ttl = Duration.ofSeconds(reservationService.ttlSeconds(message.seckillSkuId()));
        redis.opsForValue().set(SeckillKeys.dispatchPayload(requestId), payload, ttl);
        redis.opsForZSet().add(SeckillKeys.pendingDispatch(), requestId,
                System.currentTimeMillis() + INITIAL_RETRY_GRACE_MS);
        publishAsync(requestId, payload);
    }

    public void onConfirm(String requestId, boolean ack, String cause) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        if (ack) {
            redis.opsForZSet().remove(SeckillKeys.pendingDispatch(), requestId);
            redis.delete(SeckillKeys.dispatchAttempts(requestId));
        } else {
            log.warn("秒杀消息被 Broker NACK，等待重投，requestId={}，cause={}", requestId, cause);
            redis.opsForZSet().add(SeckillKeys.pendingDispatch(), requestId,
                    System.currentTimeMillis() + NACK_RETRY_DELAY_MS);
        }
    }

    public void onUnroutable(String requestId, String reason) {
        if (requestId == null || requestId.isBlank()) {
            return;
        }
        log.error("秒杀消息无法路由，requestId={}，原因={}", requestId, reason);
        redis.opsForZSet().remove(SeckillKeys.pendingDispatch(), requestId);
        redis.delete(SeckillKeys.dispatchAttempts(requestId));
        Optional<SeckillOrderMessage> loaded = loadPayload(requestId);
        if (loaded.isPresent()) {
            SeckillOrderMessage msg = loaded.get();
            reservationService.abortAndRevert(requestId, msg.memberId(), msg.seckillSkuId(), msg.quantity());
            reservationService.fail(requestId, "抢购消息无法路由");
        } else {
            reservationService.fail(requestId, "抢购消息无法路由");
        }
    }

    public Optional<SeckillOrderMessage> loadPayload(String requestId) {
        String raw = redis.opsForValue().get(SeckillKeys.dispatchPayload(requestId));
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(objectMapper.readValue(raw, SeckillOrderMessage.class));
        } catch (JsonProcessingException e) {
            log.warn("解析秒杀暂存载荷失败，requestId={}", requestId, e);
            return Optional.empty();
        }
    }

    public void retryDueDispatches(SeckillOrderMapper seckillOrderMapper) {
        Set<String> due = redis.opsForZSet().rangeByScore(
                SeckillKeys.pendingDispatch(), 0, System.currentTimeMillis(), 0, 50);
        if (due == null || due.isEmpty()) {
            return;
        }
        for (String requestId : due) {
            String payloadJson = redis.opsForValue().get(SeckillKeys.dispatchPayload(requestId));
            if (payloadJson == null || payloadJson.isBlank()) {
                redis.opsForZSet().remove(SeckillKeys.pendingDispatch(), requestId);
                continue;
            }
            SeckillOrderMessage msg;
            try {
                msg = objectMapper.readValue(payloadJson, SeckillOrderMessage.class);
            } catch (JsonProcessingException e) {
                redis.opsForZSet().remove(SeckillKeys.pendingDispatch(), requestId);
                continue;
            }
            String redisStatus = reservationService.status(requestId);
            if (SeckillReservationService.SUCCESS.equals(redisStatus)
                    || SeckillReservationService.FAILED.equals(redisStatus)) {
                redis.opsForZSet().remove(SeckillKeys.pendingDispatch(), requestId);
                redis.delete(SeckillKeys.dispatchAttempts(requestId));
                continue;
            }
            SeckillOrder existing = seckillOrderMapper.selectOne(Wrappers.<SeckillOrder>lambdaQuery()
                    .eq(SeckillOrder::getOrderSn, msg.orderSn()));
            if (existing != null) {
                reservationService.succeed(requestId, msg.orderSn());
                redis.opsForZSet().remove(SeckillKeys.pendingDispatch(), requestId);
                redis.delete(SeckillKeys.dispatchAttempts(requestId));
                continue;
            }
            String attemptsKey = SeckillKeys.dispatchAttempts(requestId);
            Long attempts = redis.opsForValue().increment(attemptsKey);
            if (attempts != null && attempts == 1L) {
                redis.expire(attemptsKey, Duration.ofHours(1));
            }
            if (attempts != null && attempts > MAX_DISPATCH_ATTEMPTS) {
                if (reservationService.placing(requestId)) {
                    redis.opsForZSet().add(SeckillKeys.pendingDispatch(), requestId,
                            System.currentTimeMillis() + 10_000L);
                    continue;
                }
                reservationService.abortAndRevert(requestId, msg.memberId(), msg.seckillSkuId(), msg.quantity());
                reservationService.fail(requestId, "抢购消息投递超时");
                redis.opsForZSet().remove(SeckillKeys.pendingDispatch(), requestId);
                redis.delete(attemptsKey);
                tradeMetrics.localMessageExhausted();
                continue;
            }
            long delayMs = (1L << Math.min(attempts == null ? 1 : attempts, 6)) * 1000L;
            redis.opsForZSet().add(SeckillKeys.pendingDispatch(), requestId, System.currentTimeMillis() + delayMs);
            publishAsync(requestId, payloadJson);
            tradeMetrics.localMessageRetried();
        }
    }

    private void publishAsync(String requestId, String payload) {
        String correlationId = SeckillKeys.CORRELATION_PREFIX + requestId;
        try {
            Message amqp = MessageBuilder.withBody(payload.getBytes(StandardCharsets.UTF_8))
                    .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                    .setCorrelationId(correlationId)
                    .setHeader("x-booth-mandatory", true)
                    .build();
            rabbitTemplate.send(SeckillMq.EXCHANGE, SeckillMq.ROUTING_KEY, amqp, new CorrelationData(correlationId));
        } catch (RuntimeException e) {
            log.warn("异步投递秒杀消息异常，等待重投，requestId={}", requestId, e);
            redis.opsForZSet().add(SeckillKeys.pendingDispatch(), requestId, System.currentTimeMillis() + 1_000L);
        }
    }

    private String toJson(SeckillOrderMessage message) {
        try {
            return objectMapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
