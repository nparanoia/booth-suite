package com.booth.trade.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.booth.common.core.exception.BizException;
import com.booth.trade.entity.SeckillActivity;
import com.booth.trade.entity.SeckillSession;
import com.booth.trade.entity.SeckillSku;
import com.booth.trade.enums.LocalMessageStatus;
import com.booth.trade.enums.ReleaseStatus;
import com.booth.trade.error.SeckillBusyException;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.TradeMetrics;
import com.booth.trade.support.SeckillMq;
import com.booth.trade.support.SeckillOrderMessage;
import com.booth.trade.support.SeckillWindow;
import com.booth.trade.vo.SeckillResultVO;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class SeckillBuyService {

    private static final long DEFAULT_CONFIRM_WAIT_MS = 1500L;

    private final SeckillAdminService adminService;
    private final SeckillReservationService reservationService;
    private final LocalMessageService localMessageService;
    private final StringRedisTemplate redis;
    private final TradeMetrics tradeMetrics;
    private final long confirmWaitMs;

    @Autowired
    public SeckillBuyService(SeckillAdminService adminService, SeckillReservationService reservationService,
                             LocalMessageService localMessageService, StringRedisTemplate redis, TradeMetrics tradeMetrics) {
        this(adminService, reservationService, localMessageService, redis, tradeMetrics, DEFAULT_CONFIRM_WAIT_MS);
    }

    SeckillBuyService(SeckillAdminService adminService, SeckillReservationService reservationService,
                      LocalMessageService localMessageService, StringRedisTemplate redis, TradeMetrics tradeMetrics,
                      long confirmWaitMs) {
        this.adminService = adminService;
        this.reservationService = reservationService;
        this.localMessageService = localMessageService;
        this.redis = redis;
        this.tradeMetrics = tradeMetrics;
        this.confirmWaitMs = confirmWaitMs;
    }

    public String path(Long memberId, Long seckillSkuId) {
        requireOpenFast(seckillSkuId);
        String path = UUID.randomUUID().toString().replace("-", "");
        redis.opsForValue().set(SeckillKeys.path(memberId, seckillSkuId), path, Duration.ofSeconds(60));
        return path;
    }

    /**
     * 第一个参数是秒杀商品 ID，热点限流按它计数。
     * 预扣阶段只走 Redis Lua 校验活动时间、限购和库存，避免热路径打到 DB/Feign；只在路由明确失败时归还库存。
     */
    @com.alibaba.csp.sentinel.annotation.SentinelResource(value = "seckillBuy", blockHandler = "blocked")
    public String buy(Long seckillSkuId, Long memberId, String path, int quantity, Long addressId) {
        String removed = redis.opsForValue().getAndDelete(SeckillKeys.path(memberId, seckillSkuId));
        BizException.throwIf(removed == null || !removed.equals(path), TradeErrorCode.SECKILL_PATH_INVALID);
        BizException.throwIf(quantity < 1, TradeErrorCode.SECKILL_LIMIT);

        long code = reservationService.reserve(seckillSkuId, memberId, quantity);
        if (code == -2 || code == -1) {
            throw new BizException(TradeErrorCode.SECKILL_NOT_STARTED);
        }
        if (code == -3) {
            throw new BizException(TradeErrorCode.SECKILL_LIMIT);
        }
        if (code != 1) {
            throw new BizException(TradeErrorCode.SECKILL_SOLD_OUT);
        }

        String requestId = IdWorker.getIdStr();
        long orderId = IdWorker.getId();
        String orderSn = LocalDate.now(SeckillWindow.ZONE).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE) + orderId;
        reservationService.queue(requestId, memberId, seckillSkuId, quantity, orderSn);
        SeckillOrderMessage message = new SeckillOrderMessage(requestId, orderSn, orderId, memberId, seckillSkuId, quantity, addressId);
        String messageId = IdWorker.getIdStr();
        CompletableFuture<LocalMessageStatus> delivery = localMessageService.registerConfirm(messageId);
        try {
            localMessageService.saveWithId(messageId, SeckillMq.BIZ_ORDER, requestId, SeckillMq.EXCHANGE,
                    SeckillMq.ROUTING_KEY, message, 0);
            if (awaitUnrouted(delivery)) {
                reservationService.abortAndRevert(requestId, memberId, seckillSkuId, quantity);
                throw new BizException(TradeErrorCode.SECKILL_QUEUE_FAILED);
            }
        } catch (RuntimeException e) {
            if (!(e instanceof BizException biz) || biz.getErrorCode() != TradeErrorCode.SECKILL_QUEUE_FAILED) {
                reservationService.abortAndRevert(requestId, memberId, seckillSkuId, quantity);
            }
            throw e;
        } finally {
            localMessageService.unregisterConfirm(messageId, delivery);
        }
        return requestId;
    }

    public String blocked(Long seckillSkuId, Long memberId, String path, int quantity, Long addressId, BlockException ex) {
        tradeMetrics.seckillLimited();
        throw new SeckillBusyException();
    }

    public SeckillResultVO result(Long memberId, String requestId) {
        return reservationService.result(memberId, requestId);
    }

    /** 只有被退回才能确定没进队列。超时或等待中断说明可能已经送达，调用方不能归还库存。 */
    private boolean awaitUnrouted(CompletableFuture<LocalMessageStatus> delivery) {
        try {
            return delivery.get(confirmWaitMs, TimeUnit.MILLISECONDS) == LocalMessageStatus.ROUTE_FAILED;
        } catch (TimeoutException | ExecutionException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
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
