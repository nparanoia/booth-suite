package com.booth.agent;

import com.booth.agent.chat.ChatRequest;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.chat.ConfirmRequest;
import com.booth.agent.common.ApiException;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.confirm.ParamFingerprints;
import com.booth.agent.session.ConversationStep;
import com.booth.agent.support.Harness;
import com.booth.agent.support.Props;
import com.booth.agent.write.WriteActionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 确认卡幂等日志、并发防重、部分唯一索引、超时查证、多明细选品与 JSON 地址载荷测试。 */
class WriteActionIdempotencyTest {

    private static final String ORDER = "202610301234567890";
    private static final String MEMBER = "Bearer member-a";

    private Harness harness;

    @BeforeEach
    void setUp() throws Exception {
        harness = new Harness(Props.rules());
    }

    @Test
    void confirmOnceWritesOnceAndSameTicketReplaysIdempotently() {
        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "idem-1"));
        assertNotNull(prep.confirm());
        assertEquals(0, harness.fakeStore.applies.get());

        String ticketId = prep.confirm().ticketId();
        ChatResponse first = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId));
        assertTrue(first.reply().contains("售后已提交") || first.reply().contains("9001"));
        assertEquals(1, harness.fakeStore.applies.get());

        ChatResponse second = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId));
        assertTrue(Boolean.TRUE.equals(second.debug().get("idempotentReplay")));
        assertTrue(second.reply().contains("未重复建单"));
        assertEquals(1, harness.fakeStore.applies.get());
    }

    @Test
    void concurrentConfirmOnSameTicketWritesOnce() throws Exception {
        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "idem-conc"));
        String ticketId = prep.confirm().ticketId();

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        harness.fakeStore.beforeApplyHook = () -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ChatResponse> f1 = pool.submit(() -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId)));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Future<Object> f2 = pool.submit(() -> {
                try {
                    return harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId));
                } catch (ApiException e) {
                    return e;
                }
            });
            Thread.sleep(120);
            release.countDown();

            ChatResponse r1 = f1.get(5, TimeUnit.SECONDS);
            assertTrue(r1.reply().contains("售后已提交"));
            Object r2 = f2.get(5, TimeUnit.SECONDS);
            if (r2 instanceof ApiException ex) {
                assertEquals(40901, ex.getCode());
            } else {
                ChatResponse resp2 = (ChatResponse) r2;
                assertTrue(Boolean.TRUE.equals(resp2.debug().get("idempotentReplay")));
            }
            assertEquals(1, harness.fakeStore.applies.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void partialUniqueIndexBlocksSecondInflightTicketForSameOrderAndAction() {
        harness.writeActions.insertPending("tk-inflight-1", "hash-old", "APPLY_RETURN", "fp1",
                ORDER, 1001L, "c1", "{\"reason\":\"七天无理由\"}", 3);

        ConfirmTicket second = harness.confirm.create("member-a", "APPLY_RETURN", ORDER, 1001L,
                "七天无理由", "由智能客服提交", "c2");
        ApiException ex = assertThrows(ApiException.class,
                () -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(second.ticketId())));
        assertEquals(40901, ex.getCode());
        assertEquals(0, harness.fakeStore.applies.get());
    }

    @Test
    void returnTimeoutWithSideEffectReconcilesWithoutReapplying() {
        harness.fakeStore.applyTimeoutsLeft.set(1);
        harness.fakeStore.applyTimeoutAfterSideEffect = true;

        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "rec-ret-hit"));
        String ticketId = prep.confirm().ticketId();

        ApiException timeout = assertThrows(ApiException.class,
                () -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId)));
        assertEquals(504, timeout.getCode());
        assertEquals(WriteActionStatus.NEED_RECONCILE,
                harness.writeActions.findByTicketId(ticketId).orElseThrow().status());
        assertEquals(1, harness.writes.pendingReconcileCount());
        assertEquals(1, harness.fakeStore.applies.get());

        ChatResponse retried = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId));
        assertTrue(Boolean.TRUE.equals(retried.debug().get("reconciled")));
        assertEquals("9001", retried.debug().get("returnId"));
        assertEquals(1, harness.fakeStore.applies.get(), "查证已生效后不得再次调用 applyReturn");
        assertEquals(WriteActionStatus.SUCCESS,
                harness.writeActions.findByTicketId(ticketId).orElseThrow().status());
    }

    @Test
    void returnTimeoutWithoutSideEffectReplaysOnRetry() {
        harness.fakeStore.applyTimeoutsLeft.set(1);
        harness.fakeStore.applyTimeoutAfterSideEffect = false;

        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "rec-ret-miss"));
        String ticketId = prep.confirm().ticketId();

        assertThrows(ApiException.class,
                () -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId)));
        assertEquals(1, harness.fakeStore.applies.get());

        ChatResponse retried = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId));
        assertTrue(retried.reply().contains("9001"));
        assertEquals(2, harness.fakeStore.applies.get());
        assertEquals(WriteActionStatus.SUCCESS,
                harness.writeActions.findByTicketId(ticketId).orElseThrow().status());
    }

    @Test
    void cancelTimeoutWithSideEffectReconcilesWithoutRecancelling() {
        harness.fakeStore.status = "WAIT_PAY";
        harness.fakeStore.cancelTimeoutsLeft.set(1);
        harness.fakeStore.cancelTimeoutAfterSideEffect = true;

        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("取消订单 " + ORDER, "rec-cancel"));
        String ticketId = prep.confirm().ticketId();

        assertThrows(ApiException.class,
                () -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId)));
        assertEquals(1, harness.fakeStore.cancels.get());

        ChatResponse retried = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId));
        assertTrue(Boolean.TRUE.equals(retried.debug().get("reconciled")));
        assertTrue(retried.reply().contains("已取消"));
        assertEquals(1, harness.fakeStore.cancels.get());
    }

    @Test
    void changeAddressTimeoutWithSideEffectReconcilesWithoutRewriting() {
        harness.fakeStore.status = "WAIT_DELIVER";
        harness.fakeStore.receiverTimeoutsLeft.set(1);
        harness.fakeStore.receiverTimeoutAfterSideEffect = true;

        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("改地址 收货人张三 手机13800138000 地址上海市浦东新区示范路1号",
                        "rec-addr", ORDER, null));
        String ticketId = prep.confirm().ticketId();

        assertThrows(ApiException.class,
                () -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId)));
        assertEquals(1, harness.fakeStore.receiverUpdates.get());

        ChatResponse retried = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId));
        assertTrue(Boolean.TRUE.equals(retried.debug().get("reconciled")));
        assertTrue(retried.reply().contains("收货地址已更新"));
        assertEquals(1, harness.fakeStore.receiverUpdates.get());
    }

    @Test
    void storeReturnExists30602BecomesFriendlySuccess() {
        harness.fakeStore.applyReturnAlreadyExists = true;
        harness.fakeStore.createdReturns.add(Map.of("id", 9009L, "orderSn", ORDER, "orderItemId", 1001L, "status", "PENDING"));

        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "ret-exists"));
        ChatResponse confirmed = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(prep.confirm().ticketId()));
        assertTrue(confirmed.reply().contains("9009"));
        assertTrue(confirmed.reply().contains("未重复建单"));
        assertEquals(WriteActionStatus.SUCCESS,
                harness.writeActions.findByTicketId(prep.confirm().ticketId()).orElseThrow().status());
    }

    @Test
    void discardClearsPendingAndBlocksForeignMember() {
        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "discard-1"));
        String ticketId = prep.confirm().ticketId();
        assertEquals(ConversationStep.AWAIT_CONFIRM, harness.session.load("member-a", "discard-1").step());

        // 对话里直接输入「确认」只重放确认卡，不直接写库
        ChatResponse textConfirm = harness.orchestrator.chat(MEMBER, new ChatRequest("确认", "discard-1"));
        assertNotNull(textConfirm.confirm());
        assertEquals(0, harness.fakeStore.applies.get());

        ApiException denied = assertThrows(ApiException.class,
                () -> harness.orchestrator.discardConfirm("Bearer member-b", new ConfirmRequest(ticketId)));
        assertEquals(40301, denied.getCode());

        ChatResponse discarded = harness.orchestrator.discardConfirm(MEMBER, new ConfirmRequest(ticketId));
        assertTrue(Boolean.TRUE.equals(discarded.debug().get("discarded")));
        assertEquals(ConversationStep.CHAT, harness.session.load("member-a", "discard-1").step());
        assertThrows(ApiException.class,
                () -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId)));
    }

    @Test
    void multiItemOrderAsksUserToChooseItemThenTargetsSpecificItem() {
        harness.fakeStore.customItems = List.of(
                Map.of("id", 1001L, "productName", "白釉马克杯", "quantity", 1, "realAmount", "49.00"),
                Map.of("id", 1002L, "productName", "手冲滤杯", "quantity", 2, "realAmount", "98.00")
        );
        ChatResponse ask = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "multi-item"));
        assertNull(ask.confirm());
        assertTrue(ask.reply().contains("1001"));
        assertTrue(ask.reply().contains("1002"));
        assertTrue(ask.reply().contains("白釉马克杯"));
        assertEquals(0, harness.fakeStore.applies.get());

        ChatResponse picked = harness.orchestrator.chat(MEMBER,
                new ChatRequest("退货 订单 " + ORDER + " 明细编号 1002", "multi-item"));
        assertNotNull(picked.confirm());
        assertEquals(1002L, picked.confirm().orderItemId());
        ChatResponse confirmed = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(picked.confirm().ticketId()));
        assertTrue(confirmed.reply().contains("1002"));
        assertEquals(1, harness.fakeStore.applies.get());
    }

    @Test
    void receiverAddressWithPipeCharacterSerializesCleanly() {
        harness.fakeStore.status = "WAIT_DELIVER";
        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("改地址 收货人张三 手机13800138000 地址上海市浦东新区A|B栋1号",
                        "pipe-addr", ORDER, null));
        assertNotNull(prep.confirm());
        ChatResponse confirmed = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(prep.confirm().ticketId()));
        assertTrue(confirmed.reply().contains("A|B栋1号"));
        assertEquals("上海市浦东新区A|B栋1号", harness.fakeStore.lastReceiver.get("receiverDetailAddress"));

        String a = ParamFingerprints.of("APPLY_RETURN", "SN1", 1L, "七天无理由", "x");
        String b = ParamFingerprints.of("APPLY_RETURN", "sn1", 1L, "七天无理由", "x");
        assertEquals(a, b);
    }

    @Test
    void unexpectedRuntimeExceptionDuringWriteMarksNeedReconcileInsteadOfStuckPending() {
        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "unexpected-err"));
        String ticketId = prep.confirm().ticketId();

        harness.fakeStore.beforeApplyHook = () -> {
            throw new IllegalStateException("unexpected codec crash");
        };

        ApiException ex = assertThrows(ApiException.class,
                () -> harness.orchestrator.confirm(MEMBER, new ConfirmRequest(ticketId)));
        assertEquals(50202, ex.getCode());
        assertEquals(WriteActionStatus.NEED_RECONCILE,
                harness.writeActions.findByTicketId(ticketId).orElseThrow().status());
        assertEquals(1, harness.writes.pendingReconcileCount());
    }
}
