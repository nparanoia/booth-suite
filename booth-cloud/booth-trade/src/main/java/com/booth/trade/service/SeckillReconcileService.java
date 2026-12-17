package com.booth.trade.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.booth.common.core.exception.BizException;
import com.booth.trade.entity.SeckillOrder;
import com.booth.trade.entity.SeckillSku;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.enums.OrderStatus;
import com.booth.trade.enums.SeckillRecordStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.SeckillOrderMapper;
import com.booth.trade.mapper.SeckillSkuMapper;
import com.booth.trade.mapper.TradeOrderMapper;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.TradeMetrics;
import com.booth.trade.vo.SeckillReconcileVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillReconcileService {

    private static final int ORDER_QUERY_BATCH = 500;

    private final SeckillOrderMapper seckillOrderMapper;
    private final SeckillSkuMapper seckillSkuMapper;
    private final TradeOrderMapper tradeOrderMapper;
    private final SeckillRestoreService seckillRestoreService;
    private final SeckillReservationService reservationService;
    private final StringRedisTemplate redis;
    private final TradeMetrics tradeMetrics;

    public SeckillReconcileVO reconcile(Long seckillSkuId) {
        return reconcile(seckillSkuId, false);
    }

    public SeckillReconcileVO reconcile(Long seckillSkuId, boolean repair) {
        SeckillSku sku = requireSku(seckillSkuId);
        List<SeckillOrder> active = loadActiveOrders(seckillSkuId);
        Map<String, TradeOrder> ordersBySn = loadOrdersBySn(active);
        List<String> repairActions = new ArrayList<>();

        if (repair) {
            boolean restoredAny = false;
            for (SeckillOrder record : active) {
                TradeOrder order = ordersBySn.get(record.getOrderSn());
                if (order != null && order.getStatus() == OrderStatus.CLOSED) {
                    seckillRestoreService.restore(record.getOrderSn());
                    repairActions.add("restored-closed:" + record.getOrderSn());
                    restoredAny = true;
                }
            }
            if (restoredAny) {
                sku = requireSku(seckillSkuId);
                active = loadActiveOrders(seckillSkuId);
                ordersBySn = loadOrdersBySn(active);
            }

            long dbReservedNow = active.stream().mapToLong(SeckillOrder::getQuantity).sum();
            int initialVal = sku.getSeckillStockInitial() != null ? sku.getSeckillStockInitial() : sku.getSeckillStock();
            int expectedDbStock = initialVal - (int) dbReservedNow;
            if (expectedDbStock >= 0 && sku.getSeckillStock() != expectedDbStock) {
                int oldStock = sku.getSeckillStock();
                int updated = seckillSkuMapper.update(null, Wrappers.<SeckillSku>lambdaUpdate()
                        .set(SeckillSku::getSeckillStock, expectedDbStock)
                        .eq(SeckillSku::getId, seckillSkuId)
                        .eq(SeckillSku::getSeckillStock, oldStock));
                if (updated == 1) {
                    sku.setSeckillStock(expectedDbStock);
                    repairActions.add("synced-db-stock:" + oldStock + "->" + expectedDbStock);
                }
            }
        }

        int initialVal = sku.getSeckillStockInitial() != null ? sku.getSeckillStockInitial() : sku.getSeckillStock();
        long dbSold = (long) initialVal - sku.getSeckillStock();
        long dbReserved = active.stream().mapToLong(SeckillOrder::getQuantity).sum();
        long openOrderQuantity = 0;
        long closing = 0;
        for (SeckillOrder record : active) {
            TradeOrder order = ordersBySn.get(record.getOrderSn());
            if (order != null && order.getStatus() == OrderStatus.CLOSED) {
                closing += record.getQuantity();
            } else if (order != null) {
                openOrderQuantity += record.getQuantity();
            }
        }

        String initial = hash(seckillSkuId, "initial");
        String remain = redis.opsForValue().get(SeckillKeys.stock(seckillSkuId));
        boolean warmed = initial != null && remain != null;
        long redisSold = warmed ? Long.parseLong(initial) - Long.parseLong(remain) : 0;

        if (repair && warmed && redisSold != dbSold && noInflightRequests()) {
            long ttlSec = reservationService.ttlSeconds(seckillSkuId);
            redis.opsForValue().set(SeckillKeys.stock(seckillSkuId),
                    String.valueOf(sku.getSeckillStock()), Duration.ofSeconds(ttlSec));
            redis.opsForHash().put(SeckillKeys.info(seckillSkuId), "initial", String.valueOf(initialVal));
            redis.expire(SeckillKeys.info(seckillSkuId), Duration.ofSeconds(ttlSec));
            repairActions.add("synced-redis-stock:" + remain + "->" + sku.getSeckillStock());
            redisSold = dbSold;
        }

        boolean stockMatched = warmed ? redisSold == dbSold && dbSold == dbReserved : dbSold == dbReserved;
        boolean matched = stockMatched && openOrderQuantity == dbReserved;
        boolean settling = stockMatched && closing > 0 && dbReserved - openOrderQuantity == closing;
        if (settling) {
            log.info("秒杀关单正在归还，seckillSkuId={}，尚未归还={}", seckillSkuId, closing);
        } else if (!matched) {
            tradeMetrics.reconcileDiff();
            log.error("秒杀对账不一致，seckillSkuId={}，Redis已售={}，数据库已售={}，有效秒杀单={}，未关闭订单={}",
                    seckillSkuId, redisSold, dbSold, dbReserved, openOrderQuantity);
        }
        return new SeckillReconcileVO(redisSold, dbSold, dbReserved, openOrderQuantity,
                matched, !repairActions.isEmpty(), List.copyOf(repairActions));
    }

    private SeckillSku requireSku(Long seckillSkuId) {
        SeckillSku sku = seckillSkuMapper.selectById(seckillSkuId);
        BizException.throwIf(sku == null, TradeErrorCode.SECKILL_NOT_FOUND);
        return sku;
    }

    private List<SeckillOrder> loadActiveOrders(Long seckillSkuId) {
        return seckillOrderMapper.selectList(Wrappers.<SeckillOrder>lambdaQuery()
                .eq(SeckillOrder::getSeckillSkuId, seckillSkuId)
                .eq(SeckillOrder::getStatus, SeckillRecordStatus.ACTIVE));
    }

    private Map<String, TradeOrder> loadOrdersBySn(List<SeckillOrder> active) {
        if (active.isEmpty()) {
            return Map.of();
        }
        List<String> orderSns = active.stream().map(SeckillOrder::getOrderSn).distinct().toList();
        Map<String, TradeOrder> bySn = new HashMap<>(orderSns.size() * 2);
        for (int i = 0; i < orderSns.size(); i += ORDER_QUERY_BATCH) {
            List<String> chunk = orderSns.subList(i, Math.min(i + ORDER_QUERY_BATCH, orderSns.size()));
            List<TradeOrder> orders = tradeOrderMapper.selectList(Wrappers.<TradeOrder>lambdaQuery()
                    .in(TradeOrder::getOrderSn, chunk));
            for (TradeOrder order : orders) {
                bySn.put(order.getOrderSn(), order);
            }
        }
        return bySn;
    }

    private boolean noInflightRequests() {
        Long pending = redis.opsForZSet().zCard(SeckillKeys.pendingDispatch());
        Long queued = redis.opsForZSet().zCard(SeckillKeys.queuedIndex());
        return (pending == null || pending == 0) && (queued == null || queued == 0);
    }

    private String hash(Long seckillSkuId, String field) {
        Object value = redis.opsForHash().get(SeckillKeys.info(seckillSkuId), field);
        return value == null ? null : value.toString();
    }
}
