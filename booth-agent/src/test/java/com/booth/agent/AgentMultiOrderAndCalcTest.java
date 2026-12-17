package com.booth.agent;

import com.booth.agent.chat.ChatRequest;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.chat.ChatViews;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.llm.ModelMessage;
import com.booth.agent.llm.ModelReply;
import com.booth.agent.llm.RequestedTool;
import com.booth.agent.session.ConversationMemory;
import com.booth.agent.support.Harness;
import com.booth.agent.support.Props;
import com.booth.agent.tool.CalculateTool;
import com.booth.agent.tool.GetProductDetailTool;
import com.booth.agent.tool.StepLog;
import com.booth.agent.tool.ToolContext;
import com.booth.agent.tool.ToolNames;
import com.booth.agent.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证前缀缓存排序、多订单隔离、多步失败兜底、库存分组与高精度计算工具。 */
class AgentMultiOrderAndCalcTest {

    private static final String ORDER_A = "202610301234567890";
    private static final String ORDER_B = "202610309999888877";
    private static final String MEMBER = "Bearer member-a";

    @Test
    void prefixCacheOrderPlacesDynamicFactsAfterHistoryTurns() throws Exception {
        Harness harness = new Harness(Props.llm());
        harness.model
                .enqueue(new ModelReply("", List.of(
                        new RequestedTool("c1", ToolNames.QUERY_ORDER, "{\"orderSn\":\"" + ORDER_A + "\"}"))))
                .enqueue(new ModelReply("已查到订单 " + ORDER_A + "。", List.of()))
                .enqueue(new ModelReply("七天无理由支持退货。", List.of()));

        harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER_A, "u-prefix"));
        harness.orchestrator.chat(MEMBER, new ChatRequest("七天无理由怎么退？", "u-prefix"));

        List<ModelMessage> secondPrompt = harness.model.seen.get(2);
        int idxUser1 = -1;
        int idxDynamicFacts = -1;
        int idxUser2 = -1;
        for (int i = 0; i < secondPrompt.size(); i++) {
            ModelMessage msg = secondPrompt.get(i);
            String content = msg.content() == null ? "" : msg.content();
            if ("user".equals(msg.role()) && content.contains("查订单")) {
                idxUser1 = i;
            }
            if ("system".equals(msg.role()) && (content.contains("会话里记住的订单号") || content.contains("结构化业务事实"))) {
                idxDynamicFacts = i;
            }
            if ("user".equals(msg.role()) && content.contains("七天无理由怎么退")) {
                idxUser2 = i;
            }
        }
        assertTrue(idxUser1 > 0, "history turn 1 should exist");
        assertTrue(idxDynamicFacts > idxUser1, "dynamic session context/facts must follow history turns to keep KV prefix cache stable");
        assertTrue(idxUser2 == secondPrompt.size() - 1 && idxUser2 > idxDynamicFacts, "latest user message must be at the end");
    }

    @Test
    void multiOrderSessionBlocksBlindWriteAutoFillWhilePreservingSingleOrderAutoFill() throws Exception {
        Harness harness = new Harness(Props.llm());
        // 单订单场景：仍允许跨轮自动带出唯一记忆单号
        harness.model
                .enqueue(new ModelReply("", List.of(
                        new RequestedTool("c1", ToolNames.QUERY_ORDER, "{\"orderSn\":\"" + ORDER_A + "\"}"))))
                .enqueue(new ModelReply("已查到订单 " + ORDER_A + "。", List.of()))
                .enqueue(new ModelReply("", List.of(
                        new RequestedTool("c2", ToolNames.PREPARE_RETURN, "{}"))));
        harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER_A, "u-single"));
        ChatResponse singleResp = harness.orchestrator.chat(MEMBER, new ChatRequest("帮我申请退货", "u-single"));
        assertNotNull(singleResp.confirm());
        assertEquals(ORDER_A, singleResp.confirm().orderSn());

        // 多订单场景：LIST_ORDERS 返回 ORDER_A 与 ORDER_B 后，用户未明说单号时不准盲目自动填单发起写准备
        Harness multi = new Harness(Props.llm());
        multi.fakeStore.customOrders = List.of(
                Map.of("orderSn", ORDER_A, "status", "COMPLETED", "payAmount", "49.00"),
                Map.of("orderSn", ORDER_B, "status", "WAIT_PAY", "payAmount", "99.00")
        );
        multi.model
                .enqueue(new ModelReply("", List.of(
                        new RequestedTool("m1", ToolNames.LIST_ORDERS, "{}"))))
                .enqueue(new ModelReply("您有两笔订单：" + ORDER_A + " 与 " + ORDER_B + "。", List.of()))
                .enqueue(new ModelReply("", List.of(
                        new RequestedTool("m2", ToolNames.PREPARE_RETURN, "{}"))))
                .enqueue(new ModelReply("请问您要退哪一笔订单？请提供具体订单号。", List.of()));

        multi.orchestrator.chat(MEMBER, new ChatRequest("查看我的订单", "u-multi"));

        ConversationMemory mem = multi.session.load("member-a", "u-multi");
        assertNotNull(mem);
        assertEquals(2, mem.recentOrderSns().size());

        ChatResponse multiWrite = multi.orchestrator.chat(MEMBER, new ChatRequest("帮我申请退货", "u-multi"));
        assertNull(multiWrite.confirm(), "multi-order write prep without explicit orderSn must NOT silently auto-fill another order");
        List<?> toolCalls = (List<?>) multiWrite.debug().get("toolCalls");
        assertNotNull(toolCalls);
        assertEquals(1, toolCalls.size());
        Map<?, ?> firstCall = (Map<?, ?>) toolCalls.get(0);
        assertEquals("PARAM", firstCall.get("errorKind"));
        assertTrue(String.valueOf(firstCall.get("message")).contains("请提供订单号"));
        List<ModelMessage> secondTurnPrompt = multi.model.seen.get(2);
        assertTrue(secondTurnPrompt.stream().anyMatch(m -> "system".equals(m.role())
                && m.content() != null && m.content().contains("当前会话涉及多个订单")));
    }

    @Test
    void multiStepWithEarlierFailurePreventsFabricatedSuccessAndDisclosesFailure() {
        StepLog failed = StepLog.stop(ToolNames.PREPARE_CANCEL, Map.of("orderSn", ORDER_A),
                "REJECTED", 1, false, false, "订单状态为已完成，不能取消");
        StepLog succeeded = StepLog.ok(ToolNames.LIST_ORDERS, Map.of(), 1,
                new ToolResult("您最近的订单有 2 笔。", null, List.of()));

        // 情形 1：模型谎称“已取消订单”，必须被截断并回退到失败步骤的真实原因
        ChatResponse fabricated = ChatViews.finish("llm", "c-1", List.of(failed, succeeded),
                "好的，已为您取消订单，请查看最新订单列表。", null);
        assertEquals("订单状态为已完成，不能取消", fabricated.reply());

        // 情形 2：模型只复述后一步成功、未提及前一步失败，ChatViews 兜底补全前置失败提示
        ChatResponse concealed = ChatViews.finish("llm", "c-2", List.of(failed, succeeded),
                "您最近的订单共有 2 笔。", null);
        assertTrue(concealed.reply().contains("前置步骤未通过"));
        assertTrue(concealed.reply().contains("不能取消"));
    }

    @Test
    void getProductDetailPartitionsInStockAheadOfOutOfStockSkus() throws Exception {
        Harness harness = new Harness(Props.rules());
        harness.fakeStore.customProductDetail = Map.of(
                "id", 88L,
                "name", "陶瓷烧水壶",
                "price", "101.12",
                "skus", List.of(
                        Map.of("id", 7497L, "price", "100.83", "availableStock", 0,
                                "specs", List.of(Map.of("value", "陶瓷"), Map.of("value", "1.5L"))),
                        Map.of("id", 3761L, "price", "101.12", "availableStock", 5,
                                "specs", List.of(Map.of("value", "陶瓷"), Map.of("value", "2L")))
                )
        );

        GetProductDetailTool tool = new GetProductDetailTool(harness.fakeStore);
        ToolResult res = tool.execute(new ToolContext(MEMBER, "member-a", "c-prod", "看烧水壶", null, null),
                Map.of("productId", 88L));
        String reply = res.reply();
        int idxIn = reply.indexOf("有货可选规格");
        int idxOut = reply.indexOf("暂缺货规格（1 个，不可推荐下单）");
        assertTrue(idxIn > 0 && idxOut > idxIn, "in-stock SKUs must be grouped before out-of-stock SKUs: " + reply);
        assertTrue(reply.indexOf("SKU 3761") < idxOut && reply.indexOf("SKU 7497") > idxOut);
    }

    @Test
    void calculateToolComputesExactCurrencyAndRejectsInvalidOrInjectionInput() {
        CalculateTool tool = new CalculateTool();
        ToolContext ctx = new ToolContext(MEMBER, "member-a", "c-calc", "算一下金额", null, null);

        assertNull(tool.validate(Map.of("expression", "235.13 + 346.97 + 511.24")));
        ToolResult r1 = tool.execute(ctx, Map.of("expression", "235.13 + 346.97 + 511.24"));
        assertTrue(r1.reply().contains("1093.34"), r1.reply());

        ToolResult r2 = tool.execute(ctx, Map.of("expression", "(499.29 + 184.13) - (452.28 + 195.15)"));
        assertTrue(r2.reply().contains("35.99"), r2.reply());

        ToolExecutionException divZero = assertThrows(ToolExecutionException.class,
                () -> tool.execute(ctx, Map.of("expression", "100 / 0")));
        assertEquals("PARAM", divZero.kind().name());

        String bad = tool.validate(Map.of("expression", "1+1; System.exit(0)"));
        assertNotNull(bad);
    }
}
