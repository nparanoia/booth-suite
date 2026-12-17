package com.booth.trade.service;

import com.booth.trade.entity.SeckillActivity;
import com.booth.trade.entity.SeckillSession;
import com.booth.trade.entity.SeckillSku;
import com.booth.trade.enums.ReleaseStatus;
import com.booth.trade.mapper.SeckillActivityMapper;
import com.booth.trade.mapper.SeckillSessionMapper;
import com.booth.trade.mapper.SeckillSkuMapper;
import com.booth.trade.support.SeckillKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeckillWarmupServiceTest {

    private SeckillActivityMapper activityMapper;
    private SeckillSessionMapper sessionMapper;
    private SeckillSkuMapper skuMapper;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private HashOperations<String, Object, Object> hashes;
    private SeckillWarmupService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        activityMapper = mock(SeckillActivityMapper.class);
        sessionMapper = mock(SeckillSessionMapper.class);
        skuMapper = mock(SeckillSkuMapper.class);
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        hashes = mock(HashOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForHash()).thenReturn(hashes);
        service = new SeckillWarmupService(activityMapper, sessionMapper, skuMapper, redis);
    }

    @Test
    void warmUsesSeckillStockInitialAndRebuildsZombieStockKeyWithoutInfo() {
        SeckillActivity activity = new SeckillActivity();
        activity.setStartDate(LocalDate.now());
        activity.setEndDate(LocalDate.now().plusDays(1));
        SeckillSession session = new SeckillSession();
        session.setStartTime(LocalTime.of(10, 0));
        session.setEndTime(LocalTime.of(12, 0));
        SeckillSku sku = new SeckillSku();
        sku.setId(7L);
        sku.setSkuId(700L);
        sku.setSeckillPrice(new BigDecimal("19.90"));
        sku.setSeckillStock(40);
        sku.setSeckillStockInitial(100);
        sku.setPerLimit(2);

        // 模拟存在无 info 元数据的僵尸 stockKey（setIfAbsent 返回 false，hasKey(info) 返回 false）
        when(redis.hasKey(SeckillKeys.info(7L))).thenReturn(false);
        when(values.setIfAbsent(eq(SeckillKeys.stock(7L)), eq("40"), any(Duration.class))).thenReturn(false);

        service.warm(activity, session, sku);

        verify(values).set(eq(SeckillKeys.stock(7L)), eq("40"), any(Duration.class));
        verify(hashes).put(SeckillKeys.info(7L), "initial", "100");
    }

    @Test
    void warmupActivityWarmsDueReleasedSessionImmediately() {
        SeckillActivity activity = new SeckillActivity();
        activity.setId(9L);
        activity.setStatus(ReleaseStatus.RELEASED);
        activity.setStartDate(LocalDate.now());
        activity.setEndDate(LocalDate.now().plusDays(1));
        SeckillSession session = new SeckillSession();
        session.setId(2L);
        session.setStatus(true);
        session.setStartTime(LocalTime.of(0, 0));
        session.setEndTime(LocalTime.of(23, 59, 59));
        SeckillSku sku = new SeckillSku();
        sku.setId(11L);
        sku.setActivityId(9L);
        sku.setSessionId(2L);
        sku.setSkuId(800L);
        sku.setSeckillPrice(new BigDecimal("9.90"));
        sku.setSeckillStock(5);
        sku.setSeckillStockInitial(5);
        sku.setPerLimit(1);

        when(activityMapper.selectById(9L)).thenReturn(activity);
        when(skuMapper.selectList(any())).thenReturn(java.util.List.of(sku));
        when(sessionMapper.selectById(2L)).thenReturn(session);
        when(values.setIfAbsent(eq(SeckillKeys.stock(11L)), eq("5"), any(Duration.class))).thenReturn(true);

        service.warmupActivity(9L);

        verify(values).setIfAbsent(eq(SeckillKeys.stock(11L)), eq("5"), any(Duration.class));
        verify(hashes).put(SeckillKeys.info(11L), "skuId", "800");
    }
}
