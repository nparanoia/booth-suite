package com.booth.trade.service;

import com.booth.common.core.exception.BizException;
import com.booth.trade.enums.LocalMessageStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.support.SeckillKeys;
import com.booth.trade.support.TradeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SeckillBuyServiceTest {

    private SeckillAdminService adminService;
    private SeckillReservationService reservationService;
    private LocalMessageService localMessageService;
    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private HashOperations<String, Object, Object> hashes;
    private SeckillBuyService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        adminService = mock(SeckillAdminService.class);
        reservationService = mock(SeckillReservationService.class);
        localMessageService = mock(LocalMessageService.class);
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        hashes = mock(HashOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForHash()).thenReturn(hashes);
        service = new SeckillBuyService(adminService, reservationService, localMessageService,
                redis, new TradeMetrics(new SimpleMeterRegistry()), 50L);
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
    void buyRejectsOnLuaWithoutTouchingDbOrLocalMessage() {
        when(values.getAndDelete(SeckillKeys.path(1L, 10L))).thenReturn("p1", "p2", "p3");
        when(reservationService.reserve(10L, 1L, 1)).thenReturn(-4L, -3L, -2L);

        assertEquals(TradeErrorCode.SECKILL_SOLD_OUT,
                assertThrows(BizException.class, () -> service.buy(10L, 1L, "p1", 1, 9L)).getErrorCode());
        assertEquals(TradeErrorCode.SECKILL_LIMIT,
                assertThrows(BizException.class, () -> service.buy(10L, 1L, "p2", 1, 9L)).getErrorCode());
        assertEquals(TradeErrorCode.SECKILL_NOT_STARTED,
                assertThrows(BizException.class, () -> service.buy(10L, 1L, "p3", 1, 9L)).getErrorCode());

        verifyNoInteractions(adminService);
        verifyNoInteractions(localMessageService);
    }

    @Test
    void buySucceedsImmediatelyWhenConfirmedWithoutDbPolling() {
        when(values.getAndDelete(SeckillKeys.path(1L, 10L))).thenReturn("p1");
        when(reservationService.reserve(10L, 1L, 1)).thenReturn(1L);
        CompletableFuture<LocalMessageStatus> confirmed = CompletableFuture.completedFuture(LocalMessageStatus.CONFIRMED);
        when(localMessageService.registerConfirm(anyString())).thenReturn(confirmed);

        String requestId = service.buy(10L, 1L, "p1", 1, 9L);

        assertNotNull(requestId);
        verify(localMessageService).saveWithId(anyString(), anyString(), eq(requestId), anyString(), anyString(), any(), eq(0L));
        verify(localMessageService).unregisterConfirm(anyString(), eq(confirmed));
        verify(localMessageService, never()).findByMessageId(anyString());
        verify(reservationService, never()).abortAndRevert(anyString(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void buyAbortsAndRevertsWhenRouteFailed() {
        when(values.getAndDelete(SeckillKeys.path(1L, 10L))).thenReturn("p1");
        when(reservationService.reserve(10L, 1L, 1)).thenReturn(1L);
        CompletableFuture<LocalMessageStatus> failed = CompletableFuture.completedFuture(LocalMessageStatus.ROUTE_FAILED);
        when(localMessageService.registerConfirm(anyString())).thenReturn(failed);

        BizException ex = assertThrows(BizException.class, () -> service.buy(10L, 1L, "p1", 1, 9L));

        assertEquals(TradeErrorCode.SECKILL_QUEUE_FAILED, ex.getErrorCode());
        verify(reservationService).abortAndRevert(anyString(), eq(1L), eq(10L), eq(1));
        verify(localMessageService).unregisterConfirm(anyString(), eq(failed));
    }

    @Test
    void buyDoesNotRevertWhenConfirmTimesOut() {
        when(values.getAndDelete(SeckillKeys.path(1L, 10L))).thenReturn("p1");
        when(reservationService.reserve(10L, 1L, 1)).thenReturn(1L);
        CompletableFuture<LocalMessageStatus> pending = new CompletableFuture<>();
        when(localMessageService.registerConfirm(anyString())).thenReturn(pending);

        String requestId = service.buy(10L, 1L, "p1", 1, 9L);

        assertNotNull(requestId);
        verify(reservationService, never()).abortAndRevert(anyString(), anyLong(), anyLong(), anyInt());
        verify(localMessageService).unregisterConfirm(anyString(), eq(pending));
    }
}
