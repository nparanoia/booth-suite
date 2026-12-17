package com.booth.trade.service;

import com.booth.common.core.exception.BizException;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.SeckillOrderMessage;
import com.booth.trade.support.TradeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeckillBuyServiceTest {

    private SeckillAdminService adminService;
    private SeckillReservationService reservationService;
    private SeckillDispatchService dispatchService;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private HashOperations<String, Object, Object> hashes;
    private SeckillBuyService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        adminService = mock(SeckillAdminService.class);
        reservationService = mock(SeckillReservationService.class);
        dispatchService = mock(SeckillDispatchService.class);
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        hashes = mock(HashOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForHash()).thenReturn(hashes);
        service = new SeckillBuyService(adminService, reservationService, dispatchService,
                redis, new TradeMetrics(new SimpleMeterRegistry()));
    }

    @Test
    void pathUsesRedisWindowWithoutTouchingDbWhenWarmed() {
        long now = System.currentTimeMillis();
        when(hashes.multiGet(SeckillKeys.info(10L), List.of("start", "end")))
                .thenReturn(List.of(String.valueOf(now - 60_000), String.valueOf(now + 60_000)));

        String path = service.path(1L, 10L);

        assertNotNull(path);
        verify(values).set(eq(SeckillKeys.path(1L, 10L)), eq(path), eq(Duration.ofSeconds(60)));
        verifyNoInteractions(adminService);
    }

    @Test
    void pathRejectsExpiredRedisWindowWithoutTouchingDb() {
        long now = System.currentTimeMillis();
        when(hashes.multiGet(SeckillKeys.info(10L), List.of("start", "end")))
                .thenReturn(List.of(String.valueOf(now - 120_000), String.valueOf(now - 10_000)));

        BizException ex = assertThrows(BizException.class, () -> service.path(1L, 10L));
        assertEquals(TradeErrorCode.SECKILL_NOT_STARTED, ex.getErrorCode());
        verifyNoInteractions(adminService);
    }

    @Test
    void buyRejectsOnLuaWithoutTouchingDbOrDispatch() {
        when(values.getAndDelete(SeckillKeys.path(1L, 10L))).thenReturn("p1", "p2", "p3");
        when(reservationService.reserve(10L, 1L, 1)).thenReturn(-4L, -3L, -2L);

        assertEquals(TradeErrorCode.SECKILL_SOLD_OUT,
                assertThrows(BizException.class, () -> service.buy(10L, 1L, "p1", 1, 9L)).getErrorCode());
        assertEquals(TradeErrorCode.SECKILL_LIMIT,
                assertThrows(BizException.class, () -> service.buy(10L, 1L, "p2", 1, 9L)).getErrorCode());
        assertEquals(TradeErrorCode.SECKILL_NOT_STARTED,
                assertThrows(BizException.class, () -> service.buy(10L, 1L, "p3", 1, 9L)).getErrorCode());

        verifyNoInteractions(adminService);
        verifyNoInteractions(dispatchService);
    }

    @Test
    void buyQueuesAndDispatchesAsynchronouslyWithoutBlockingOrDbWrites() {
        when(values.getAndDelete(SeckillKeys.path(1L, 10L))).thenReturn("p1");
        when(reservationService.reserve(10L, 1L, 1)).thenReturn(1L);

        String requestId = service.buy(10L, 1L, "p1", 1, 9L);

        assertNotNull(requestId);
        verify(reservationService).queue(eq(requestId), eq(1L), eq(10L), eq(1), anyString());
        verify(dispatchService).enqueueAndSend(any(SeckillOrderMessage.class));
        verify(reservationService, never()).abortAndRevert(anyString(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void buyAbortsAndRevertsWhenDispatchEnqueueThrows() {
        when(values.getAndDelete(SeckillKeys.path(1L, 10L))).thenReturn("p1");
        when(reservationService.reserve(10L, 1L, 1)).thenReturn(1L);
        doThrow(new RuntimeException("redis down")).when(dispatchService).enqueueAndSend(any());

        assertThrows(RuntimeException.class, () -> service.buy(10L, 1L, "p1", 1, 9L));

        verify(reservationService).abortAndRevert(anyString(), eq(1L), eq(10L), eq(1));
    }
}
