package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeckillReconcileServiceTest {

    private SeckillOrderMapper seckillOrderMapper;
    private SeckillSkuMapper seckillSkuMapper;
    private TradeOrderMapper tradeOrderMapper;
    private SeckillRestoreService seckillRestoreService;
    private SeckillReservationService reservationService;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private HashOperations<String, Object, Object> hashes;
    private ZSetOperations<String, String> zsets;
    private SeckillReconcileService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), SeckillOrder.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), SeckillSku.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), TradeOrder.class);

        seckillOrderMapper = mock(SeckillOrderMapper.class);
        seckillSkuMapper = mock(SeckillSkuMapper.class);
        tradeOrderMapper = mock(TradeOrderMapper.class);
        seckillRestoreService = mock(SeckillRestoreService.class);
        reservationService = mock(SeckillReservationService.class);
        when(reservationService.ttlSeconds(1L)).thenReturn(3600L);

        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        hashes = mock(HashOperations.class);
        zsets = mock(ZSetOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForHash()).thenReturn(hashes);
        when(redis.opsForZSet()).thenReturn(zsets);

        service = new SeckillReconcileService(
                seckillOrderMapper,
                seckillSkuMapper,
                tradeOrderMapper,
                seckillRestoreService,
                reservationService,
                redis,
                new TradeMetrics(new SimpleMeterRegistry()));
    }

    @Test
    void throwsNotFoundWhenSkuMissing() {
        when(seckillSkuMapper.selectById(999L)).thenReturn(null);
        BizException ex = assertThrows(BizException.class, () -> service.reconcile(999L, false));
        assertEquals(TradeErrorCode.SECKILL_NOT_FOUND, ex.getErrorCode());
    }

    @Test
    void repairRestoresClosedOrdersSyncsDbAndRedisAndBatchQueriesTradeOrders() {
        SeckillSku beforeSku = new SeckillSku();
        beforeSku.setId(1L);
        beforeSku.setSeckillStockInitial(10);
        beforeSku.setSeckillStock(7); // 偏少 1 件

        SeckillSku afterRestoreSku = new SeckillSku();
        afterRestoreSku.setId(1L);
        afterRestoreSku.setSeckillStockInitial(10);
        afterRestoreSku.setSeckillStock(8); // restore 后仍比 expected(9) 少 1

        SeckillOrder openSeckill = new SeckillOrder();
        openSeckill.setOrderSn("ORD-OPEN");
        openSeckill.setQuantity(1);
        openSeckill.setStatus(SeckillRecordStatus.ACTIVE);

        SeckillOrder closedSeckill = new SeckillOrder();
        closedSeckill.setOrderSn("ORD-CLOSED");
        closedSeckill.setQuantity(1);
        closedSeckill.setStatus(SeckillRecordStatus.ACTIVE);

        TradeOrder openOrder = new TradeOrder();
        openOrder.setOrderSn("ORD-OPEN");
        openOrder.setStatus(OrderStatus.WAIT_DELIVER);

        TradeOrder closedOrder = new TradeOrder();
        closedOrder.setOrderSn("ORD-CLOSED");
        closedOrder.setStatus(OrderStatus.CLOSED);

        when(seckillSkuMapper.selectById(1L)).thenReturn(beforeSku, afterRestoreSku);
        when(seckillOrderMapper.selectList(any()))
                .thenReturn(List.of(openSeckill, closedSeckill), List.of(openSeckill));
        when(tradeOrderMapper.selectList(any()))
                .thenReturn(List.of(openOrder, closedOrder), List.of(openOrder));
        when(seckillSkuMapper.update(isNull(), any())).thenReturn(1);
        when(hashes.get(SeckillKeys.info(1L), "initial")).thenReturn("10");
        when(values.get(SeckillKeys.stock(1L))).thenReturn("7");
        when(zsets.zCard(SeckillKeys.pendingDispatch())).thenReturn(0L);
        when(zsets.zCard(SeckillKeys.queuedIndex())).thenReturn(0L);

        SeckillReconcileVO vo = service.reconcile(1L, true);

        verify(seckillRestoreService).restore("ORD-CLOSED");
        verify(seckillSkuMapper).update(isNull(), any());
        verify(values).set(SeckillKeys.stock(1L), "9", Duration.ofSeconds(3600));
        verify(tradeOrderMapper, times(2)).selectList(any());
        assertTrue(vo.matched());
        assertTrue(vo.repaired());
        assertEquals(1L, vo.redisSold());
        assertEquals(1L, vo.dbSold());
        assertEquals(1L, vo.dbReserved());
        assertEquals(1L, vo.openOrderQuantity());
        assertFalse(vo.repairActions().isEmpty());
    }
}
