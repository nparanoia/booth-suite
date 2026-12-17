package com.booth.trade.service;

import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.booth.common.core.exception.BizException;
import com.booth.trade.entity.SeckillActivity;
import com.booth.trade.entity.SeckillSession;
import com.booth.trade.entity.SeckillSku;
import com.booth.trade.enums.ReleaseStatus;
import com.booth.trade.error.SeckillBusyException;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.SeckillOrderMessage;
import com.booth.trade.support.SeckillWindow;
import com.booth.trade.support.TradeMetrics;
import com.booth.trade.vo.SeckillResultVO;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SeckillBuyService {

    private final SeckillAdminService adminService;
    private final SeckillReservationService reservationService;
    private final SeckillDispatchService dispatchService;
    private final StringRedisTemplate redis;
    private final TradeMetrics tradeMetrics;

    public String path(Long memberId, Long seckillSkuId) {
        requireOpenFast(seckillSkuId);
        String path = UUID.randomUUID().toString().replace("-", "");
        redis.opsForValue().set(SeckillKeys.path(memberId, seckillSkuId), path, Duration.ofSeconds(60));
        return path;
    }

    /**
     * 第一个参数是秒杀商品 ID，热点限流按它计数。
     * 热路径全程只在 Redis 预扣与暂存载荷并异步发往 MQ，不写 MySQL 也不阻塞等待 Confirm。
     */
    @com.alibaba.csp.sentinel.annotation.SentinelResource(value = "seckillBuy", blockHandler = "blocked")
    public String buy(Long seckillSkuId, Long memberId, String path, int quantity, Long addressId) {
        String removed = redis.opsForValue().getAndDelete(SeckillKeys.path(memberId, seckillSkuId));
        BizException.throwIf(removed == null || !removed.equals(path), TradeErrorCode.SECKILL_PATH_INVALID);
        BizException.throwIf(quantity < 1, TradeErrorCode.SECKILL_LIMIT);

        long started = System.nanoTime();
        try {
            long code = reservationService.reserve(seckillSkuId, memberId, quantity);
            if (code == -2 || code == -1) {
                tradeMetrics.seckillReserveOutcome("not_started");
                throw new BizException(TradeErrorCode.SECKILL_NOT_STARTED);
            }
            if (code == -3) {
                tradeMetrics.seckillReserveOutcome("repeat");
                throw new BizException(TradeErrorCode.SECKILL_LIMIT);
            }
            if (code != 1) {
                tradeMetrics.seckillReserveOutcome("sold_out");
                throw new BizException(TradeErrorCode.SECKILL_SOLD_OUT);
            }
            tradeMetrics.seckillReserveOutcome("accepted");

            String requestId = IdWorker.getIdStr();
            long orderId = IdWorker.getId();
            String orderSn = LocalDate.now(SeckillWindow.ZONE).format(DateTimeFormatter.BASIC_ISO_DATE) + orderId;
            SeckillOrderMessage message = new SeckillOrderMessage(
                    requestId, orderSn, orderId, memberId, seckillSkuId, quantity, addressId);
            try {
                reservationService.queue(requestId, memberId, seckillSkuId, quantity, orderSn);
                dispatchService.enqueueAndSend(message);
            } catch (RuntimeException e) {
                reservationService.abortAndRevert(requestId, memberId, seckillSkuId, quantity);
                throw e;
            }
            return requestId;
        } finally {
            tradeMetrics.recordSeckillReserveDuration(System.nanoTime() - started);
        }
    }

    public String blocked(Long seckillSkuId, Long memberId, String path, int quantity, Long addressId, BlockException ex) {
        tradeMetrics.seckillLimited();
        throw new SeckillBusyException();
    }

    public SeckillResultVO result(Long memberId, String requestId) {
        return reservationService.result(memberId, requestId);
    }

    private void requireOpenFast(Long seckillSkuId) {
        List<Object> window = redis.opsForHash().multiGet(SeckillKeys.info(seckillSkuId), List.of("start", "end"));
        if (window != null && window.size() == 2 && window.get(0) != null && window.get(1) != null) {
            long start = Long.parseLong(window.get(0).toString());
            long end = Long.parseLong(window.get(1).toString());
            long now = System.currentTimeMillis();
            BizException.throwIf(now < start || now > end, TradeErrorCode.SECKILL_NOT_STARTED);
            return;
        }
        requireOpen(seckillSkuId);
    }

    private void requireOpen(Long seckillSkuId) {
        SeckillSku sku = adminService.requireSku(seckillSkuId);
        SeckillActivity activity = adminService.requireActivity(sku.getActivityId());
        SeckillSession session = adminService.requireSession(sku.getSessionId());
        LocalDate today = LocalDate.now(SeckillWindow.ZONE);
        boolean open = activity.getStatus() == ReleaseStatus.RELEASED
                && SeckillWindow.covers(activity, today)
                && Boolean.TRUE.equals(session.getStatus())
                && SeckillWindow.openNow(session);
        BizException.throwIf(!open, TradeErrorCode.SECKILL_NOT_STARTED);
    }
}
