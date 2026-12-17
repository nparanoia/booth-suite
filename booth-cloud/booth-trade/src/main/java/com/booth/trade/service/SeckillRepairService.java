package com.booth.trade.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.booth.trade.entity.LocalMessage;
import com.booth.trade.entity.SeckillOrder;
import com.booth.trade.enums.LocalMessageStatus;
import com.booth.trade.mapper.LocalMessageMapper;
import com.booth.trade.mapper.SeckillOrderMapper;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.SeckillMq;
import com.booth.trade.support.SeckillOrderMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 秒杀异常兜底：
 * 1) 重投 Redis 暂存中待确认或 NACK 的秒杀派发消息；
 * 2) 扫描长时间滞留 QUEUED 且未在落单中的请求并触发补偿释放；
 * 3) 兼容修复历史 LocalMessage 表中的 ROUTE_FAILED / FAILED 记录。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillRepairService {

    private static final long STUCK_QUEUED_MS = 120_000L;

    private final LocalMessageMapper localMessageMapper;
    private final SeckillOrderMapper seckillOrderMapper;
    private final SeckillReservationService reservationService;
    private final SeckillDispatchService dispatchService;
    private final SeckillPlaceService placeService;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public void repairUndelivered() {
        dispatchService.retryDueDispatches(seckillOrderMapper);
        repairStuckQueued();
        repairLegacyLocalMessages();
    }

    private void repairStuckQueued() {
        long deadline = System.currentTimeMillis() - STUCK_QUEUED_MS;
        Set<String> stuck = redis.opsForZSet().rangeByScore(SeckillKeys.queuedIndex(), 0, deadline, 0, 50);
        if (stuck == null || stuck.isEmpty()) {
            return;
        }
        for (String requestId : stuck) {
            try {
                String status = reservationService.status(requestId);
                if (SeckillReservationService.SUCCESS.equals(status)
                        || SeckillReservationService.FAILED.equals(status)) {
                    redis.opsForZSet().remove(SeckillKeys.queuedIndex(), requestId);
                    continue;
                }
                Optional<SeckillOrderMessage> payload = dispatchService.loadPayload(requestId);
                if (payload.isEmpty()) {
                    redis.opsForZSet().remove(SeckillKeys.queuedIndex(), requestId);
                    continue;
                }
                if (reservationService.placing(requestId)) {
                    continue;
                }
                placeService.compensateDeadLetter(payload.get(), "抢购超时未落单，已释放名额");
            } catch (RuntimeException e) {
                log.warn("修复超时排队秒杀请求失败，requestId={}", requestId, e);
            }
        }
    }

    private void repairLegacyLocalMessages() {
        List<LocalMessage> messages = localMessageMapper.selectList(Wrappers.<LocalMessage>lambdaQuery()
                .eq(LocalMessage::getBizType, SeckillMq.BIZ_ORDER)
                .in(LocalMessage::getStatus, LocalMessageStatus.ROUTE_FAILED, LocalMessageStatus.FAILED)
                .ge(LocalMessage::getCreateTime, LocalDateTime.now().minusDays(1))
                .orderByAsc(LocalMessage::getId)
                .last("LIMIT 50"));
        for (LocalMessage message : messages) {
            try {
                SeckillOrderMessage body = objectMapper.readValue(message.getPayload(), SeckillOrderMessage.class);
                String status = reservationService.status(body.requestId());
                if (SeckillReservationService.SUCCESS.equals(status)
                        || SeckillReservationService.FAILED.equals(status)) {
                    continue;
                }
                reservationService.markAborted(body.requestId(), body.seckillSkuId());
                SeckillOrder existing = seckillOrderMapper.selectOne(Wrappers.<SeckillOrder>lambdaQuery()
                        .eq(SeckillOrder::getOrderSn, body.orderSn()));
                if (existing != null) {
                    reservationService.succeed(body.requestId(), body.orderSn());
                    continue;
                }
                if (reservationService.placing(body.requestId())) {
                    continue;
                }
                reservationService.revertRequest(body.requestId(), body.memberId(), body.seckillSkuId(), body.quantity());
                reservationService.fail(body.requestId(), "抢购消息没有送达");
            } catch (Exception e) {
                log.warn("补救秒杀消息失败，messageId={}", message.getMessageId(), e);
            }
        }
    }
}
