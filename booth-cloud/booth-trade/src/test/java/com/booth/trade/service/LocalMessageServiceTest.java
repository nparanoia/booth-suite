package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.booth.trade.entity.LocalMessage;
import com.booth.trade.enums.LocalMessageStatus;
import com.booth.trade.mapper.LocalMessageMapper;
import com.booth.trade.support.TradeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LocalMessageServiceTest {

    private LocalMessageMapper mapper;
    private RabbitTemplate rabbitTemplate;
    private SimpleMeterRegistry meterRegistry;
    private TradeMetrics tradeMetrics;
    private LocalMessageService service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), LocalMessage.class);
        mapper = mock(LocalMessageMapper.class);
        rabbitTemplate = mock(RabbitTemplate.class);
        meterRegistry = new SimpleMeterRegistry();
        tradeMetrics = new TradeMetrics(meterRegistry);
        service = new LocalMessageService(mapper, new ObjectMapper(), rabbitTemplate, tradeMetrics);
    }

    @AfterEach
    void cleanSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void saveInsideTransactionSendsOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        doAnswer(inv -> {
            LocalMessage m = inv.getArgument(0);
            m.setId(42L);
            return 1;
        }).when(mapper).insert(any(LocalMessage.class));

        LocalMessage persisted = new LocalMessage();
        persisted.setId(42L);
        persisted.setMessageId("msg-42");
        persisted.setExchange("booth.order.delay");
        persisted.setRoutingKey("order.timeout");
        persisted.setPayload("{\"orderSn\":\"ORD1\"}");
        persisted.setDelayMs(60000L);
        persisted.setStatus(LocalMessageStatus.PENDING);
        when(mapper.selectById(42L)).thenReturn(persisted);

        String messageId = service.save("ORDER_TIMEOUT", "ORD1", "booth.order.delay", "order.timeout",
                Map.of("orderSn", "ORD1"), 60000L);
        assertNotNull(messageId);
        verify(rabbitTemplate, never()).send(any(), any(), any(), any());

        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            sync.afterCommit();
        }
        verify(rabbitTemplate).send(eq("booth.order.delay"), eq("order.timeout"),
                any(Message.class), any(CorrelationData.class));
    }

    @Test
    void markConfirmedAndUnroutableUpdateStatus() {
        when(mapper.update(isNull(), any())).thenReturn(1);
        service.markConfirmed("m1");
        service.markUnroutable("m2", "x".repeat(600));
        verify(mapper, org.mockito.Mockito.times(2)).update(isNull(), any());
    }

    @Test
    void retryDueHandlesCasClaimSkipAndExhaustion() {
        LocalMessage claimable = pending(1L, "m-1", 1);
        LocalMessage raced = pending(2L, "m-2", 2);
        LocalMessage exhausted = pending(3L, "m-3", LocalMessageService.MAX_RETRY);

        when(mapper.selectList(any())).thenReturn(List.of(claimable, raced, exhausted));
        when(mapper.update(isNull(), any())).thenReturn(1, 0, 1);
        when(mapper.selectById(1L)).thenReturn(claimable);

        service.retryDue();

        verify(rabbitTemplate).send(eq("ex"), eq("rk"), any(Message.class), any(CorrelationData.class));
        verify(mapper, never()).selectById(2L);
        assertEquals(1.0, meterRegistry.counter("booth.local.message.retries").count());
        assertEquals(1.0, meterRegistry.counter("booth.local.message.exhausted").count());
    }

    @Test
    void inflightConfirmFutureCompletesOnConfirmAndRouteFailure() {
        CompletableFuture<LocalMessageStatus> confirmFuture = service.registerConfirm("m-ok");
        when(mapper.update(isNull(), any())).thenReturn(1);
        service.markConfirmed("m-ok");
        assertEquals(LocalMessageStatus.CONFIRMED, confirmFuture.getNow(null));

        CompletableFuture<LocalMessageStatus> routeFuture = service.registerConfirm("m-fail");
        service.markUnroutable("m-fail", "NO_ROUTE");
        assertEquals(LocalMessageStatus.ROUTE_FAILED, routeFuture.getNow(null));

        // 已经 ROUTE_FAILED 时即便晚到的 confirm 更新返回 0，也不能覆盖成 CONFIRMED
        when(mapper.update(isNull(), any())).thenReturn(0);
        CompletableFuture<LocalMessageStatus> unflipped = service.registerConfirm("m-late");
        service.markConfirmed("m-late");
        assertFalse(unflipped.isDone());
        service.unregisterConfirm("m-late", unflipped);
        service.markUnroutable("m-late", "NO_ROUTE");
        assertFalse(unflipped.isDone());
        assertTrue(true);
    }

    @Test
    void purgeConfirmedBeforeDeletesExpiredBatchAndSkipsWhenEmpty() {
        when(mapper.selectList(any())).thenReturn(List.of());
        assertEquals(0, service.purgeConfirmedBefore(7, 500));
        verify(mapper, never()).delete(any());

        LocalMessage m1 = pending(10L, "m-10", 0);
        m1.setStatus(LocalMessageStatus.CONFIRMED);
        LocalMessage m2 = pending(11L, "m-11", 0);
        m2.setStatus(LocalMessageStatus.CONFIRMED);
        when(mapper.selectList(any())).thenReturn(List.of(m1, m2));
        when(mapper.delete(any())).thenReturn(2);

        assertEquals(2, service.purgeConfirmedBefore(7, 500));
        verify(mapper).delete(any());
    }

    private static LocalMessage pending(long id, String messageId, int retryCount) {
        LocalMessage m = new LocalMessage();
        m.setId(id);
        m.setMessageId(messageId);
        m.setBizKey("ORD-" + id);
        m.setExchange("ex");
        m.setRoutingKey("rk");
        m.setPayload("{}");
        m.setDelayMs(0L);
        m.setStatus(LocalMessageStatus.PENDING);
        m.setRetryCount(retryCount);
        m.setNextRetryTime(LocalDateTime.now().minusSeconds(1));
        return m;
    }
}
