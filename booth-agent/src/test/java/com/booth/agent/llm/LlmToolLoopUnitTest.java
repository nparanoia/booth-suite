package com.booth.agent.llm;

import com.booth.agent.chat.ChatRequest;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.chat.ChatViews;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.intent.IntentRouter;
import com.booth.agent.session.ConversationStep;
import com.booth.agent.session.SessionService;
import com.booth.agent.store.StoreApi;
import com.booth.agent.support.FakeStore;
import com.booth.agent.support.InMemoryConfirmStore;
import com.booth.agent.support.Props;
import com.booth.agent.support.ScriptedChatModel;
import com.booth.agent.tool.ListReturnsTool;
import com.booth.agent.tool.PrepareReturnTool;
import com.booth.agent.tool.QueryOrderTool;
import com.booth.agent.tool.StepLog;
import com.booth.agent.tool.ToolContext;
import com.booth.agent.tool.ToolExecutor;
import com.booth.agent.tool.ToolRegistry;
import com.booth.agent.tool.ToolResult;
import com.booth.agent.tool.TurnGuard;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.trace.TraceMask;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmToolLoopUnitTest {

    private final ObjectMapper mapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    @Test
    void turnGuardTerminationStopsSubsequentToolCallsInMemberAssistantTools() {
        BoothAgentProperties props = Props.llm();
        InMemoryConfirmStore store = new InMemoryConfirmStore();
        ConfirmService confirm = new ConfirmService(store, mapper, props);
        FakeStore fakeStore = new FakeStore();
        ToolRegistry registry = new ToolRegistry(List.of(
                new QueryOrderTool(fakeStore),
                new ListReturnsTool(fakeStore),
                new PrepareReturnTool(fakeStore, confirm, props)));
        ToolExecutor executor = new ToolExecutor(registry, mapper, props);
        MemberAssistantTools tools = new MemberAssistantTools(executor);

        TurnGuard guard = executor.newTurn();
        List<StepLog> steps = Collections.synchronizedList(new ArrayList<>());
        ToolContext ctx = new ToolContext("member-a", "m:1001", "conv-stop", "申请退货", null, null);
        org.springframework.ai.chat.model.ToolContext aiCtx = new org.springframework.ai.chat.model.ToolContext(Map.of(
                MemberAssistantTools.CTX_TOOL_CONTEXT, ctx,
                MemberAssistantTools.CTX_GUARD, guard,
                MemberAssistantTools.CTX_STEPS, steps,
                MemberAssistantTools.CTX_ORDER_SN, fakeStore.orderSn));

        String first = tools.prepare_return(fakeStore.orderSn, null, null, aiCtx);
        assertTrue(first.contains("待确认"));
        assertTrue(guard.isTerminated());
        assertEquals(1, steps.size());

        String second = tools.list_returns(aiCtx);
        assertTrue(second.contains("CONFIRM_REQUIRED"));
        assertEquals(1, steps.size());
        assertEquals(0, fakeStore.lists.get());
    }

    @Test
    void chatViewsFinishPreservesConfirmCardEvenIfTrailingStepExists() {
        ChatResponse.ConfirmCard card = new ChatResponse.ConfirmCard(
                "tk-99", "APPLY_RETURN", "202610301234567890", 1001L, "七天无理由", "summary");
        StepLog confirmStep = StepLog.ok("prepare_return", Map.of(), 1, new ToolResult("请确认", card, List.of()));
        StepLog trailing = StepLog.ok("list_returns", Map.of(), 1, new ToolResult("暂无售后", null, List.of()));

        ChatResponse response = ChatViews.finish("llm", "c1", List.of(confirmStep, trailing), "完成", null);
        assertNotNull(response.confirm());
        assertEquals("tk-99", response.confirm().ticketId());
        assertEquals("CONFIRM_REQUIRED", response.debug().get("stoppedReason"));
        assertEquals("AFTER_SALE", response.intent());
    }

    @Test
    void slotClarificationWithoutOrderSnIsAcceptedWhileFabricatedStateFallsBack() {
        BoothAgentProperties props = Props.llm();
        InMemoryConfirmStore store = new InMemoryConfirmStore();
        ConfirmService confirm = new ConfirmService(store, mapper, props);
        SessionService session = new SessionService(store, mapper, confirm);
        StoreApi fakeStore = new FakeStore();
        ToolRegistry registry = new ToolRegistry(List.of(new QueryOrderTool(fakeStore)));
        ToolExecutor executor = new ToolExecutor(registry, mapper, props);
        ScriptedChatModel model = new ScriptedChatModel();
        LlmToolLoop loop = LlmToolLoop.forTests(model, executor, registry, new IntentRouter(), mapper, session, props);

        model.enqueue(new ModelReply("请问您要办理退货的订单号是多少？", List.of()));
        ChatResponse clarified = loop.chat("member-a", "m:1001",
                new ChatRequest("我要退货", "c-slot"), "c-slot", null, null);
        assertTrue(clarified.reply().contains("订单号"));
        assertEquals("AFTER_SALE", clarified.intent());
        session.remember("m:1001", "c-slot", "我要退货", clarified);
        assertEquals(ConversationStep.NEED_ORDER_SN, session.load("m:1001", "c-slot").step());

        model.enqueue(new ModelReply("您的订单已发货，请查收", List.of()));
        assertThrows(UseRuleFallback.class, () -> loop.chat("member-a", "m:1001",
                new ChatRequest("我要退货", "c-hallucinate"), "c-hallucinate", null, null));

        model.enqueue(new ModelReply("一般商城支持7天无理由退货", List.of()));
        assertThrows(UseRuleFallback.class, () -> loop.chat("member-a", "m:1001",
                new ChatRequest("7天无理由退货怎么算", "c-policy-no-tool"), "c-policy-no-tool", null, null));
    }

    @Test
    void traceMaskHidesReceiverPhoneAndAddress() {
        String summarized = TraceMask.summarize(Map.of(
                "orderSn", "202610301234567890",
                "receiverPhone", "13800138000",
                "receiverDetailAddress", "上海市浦东新区XX路1号",
                "receiverName", "张三"));
        assertTrue(summarized.contains("orderSn=202610301234567890"));
        assertFalse(summarized.contains("13800138000"));
        assertFalse(summarized.contains("浦东"));
        assertFalse(summarized.contains("张三"));
        assertEquals(ToolErrorKind.UNAVAILABLE.name(), "UNAVAILABLE");
    }
}
