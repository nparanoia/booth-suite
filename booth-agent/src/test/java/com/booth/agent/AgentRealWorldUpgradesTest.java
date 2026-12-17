package com.booth.agent;

import com.booth.agent.chat.ChatListener;
import com.booth.agent.chat.ChatRequest;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.chat.ChatRun;
import com.booth.agent.session.ConversationMemory;
import com.booth.agent.session.ConversationStep;
import com.booth.agent.support.Harness;
import com.booth.agent.support.Props;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import reactor.core.publisher.Flux;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 覆盖售前商品导购、免单号查单、确认卡跨插问保留、结构化事实记忆、流式政策精炼、7天签收窗口及工单化转人工。 */
class AgentRealWorldUpgradesTest {

    private static final String ORDER = "202610301234567890";
    private static final String MEMBER = "Bearer member-a";

    @Test
    void preSaleAndOrderDiscoveryAndEnrichedQueryOrderWorkEndToEnd() throws Exception {
        Harness harness = new Harness(Props.rules());
        harness.fakeStore.customItems = List.of(
                Map.of("id", 1001L, "productName", "白釉马克杯", "quantity", 1, "realAmount", "49.00"),
                Map.of("id", 1002L, "productName", "手冲滤杯", "quantity", 2, "realAmount", "98.00")
        );

        ChatResponse orders = harness.orchestrator.chat(MEMBER, new ChatRequest("查看我的订单", "u-orders"));
        assertEquals("ORDER_LIST", orders.intent());
        assertTrue(orders.reply().contains(ORDER));
        assertEquals(1, harness.fakeStore.orderLists.get());

        ChatResponse detail = harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER, "u-orders"));
        assertEquals("ORDER_QUERY", detail.intent());
        assertTrue(detail.reply().contains("白釉马克杯"));
        assertTrue(detail.reply().contains("1001"));

        ChatResponse products = harness.orchestrator.chat(MEMBER, new ChatRequest("有没有卖长绒棉盖毯，多少钱", "u-presale"));
        assertEquals("PRODUCT_QUERY", products.intent());
        assertTrue(products.reply().contains("素织新疆长绒棉针织空调盖毯"));
        assertTrue(products.reply().contains("169.00"));
        assertEquals(1, harness.fakeStore.productSearches.get());
    }

    @Test
    void confirmCardSurvivesReadOnlySideQuestionAndFactsPersistAcrossTurns() throws Exception {
        Harness harness = new Harness(Props.rules());

        ChatResponse prep = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "u-preserve"));
        assertNotNull(prep.confirm());
        String ticketId = prep.confirm().ticketId();
        assertEquals(ConversationStep.AWAIT_CONFIRM, harness.session.load("member-a", "u-preserve").step());

        ChatResponse sidePolicy = harness.orchestrator.chat(MEMBER,
                new ChatRequest("运费险怎么赔", "u-preserve"));
        assertEquals("POLICY", sidePolicy.intent());
        assertTrue(sidePolicy.sources().contains("freight-insurance.md"));

        ConversationMemory afterSide = harness.session.load("member-a", "u-preserve");
        assertEquals(ConversationStep.AWAIT_CONFIRM, afterSide.step());
        assertEquals(ticketId, afterSide.ticketId());

        ChatResponse replayed = harness.orchestrator.chat(MEMBER, new ChatRequest("确认", "u-preserve"));
        assertNotNull(replayed.confirm());
        assertEquals(ticketId, replayed.confirm().ticketId());

        ChatResponse query = harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER, "u-facts"));
        assertTrue(query.reply().contains("已完成"));
        ConversationMemory withFacts = harness.session.load("member-a", "u-facts");
        assertNotNull(withFacts.facts());
        assertTrue(withFacts.facts().contains("query_order"));
    }

    @Test
    void policyHitStreamsLiveSynthesizedReplyWhileProtectingFactsAndMisses() throws Exception {
        ScriptedChatModel chatModel = new ScriptedChatModel();
        chatModel.enqueueToolCall("c1", "search_policy", "{\"question\":\"定制商品支持七天无理由吗\"}");
        chatModel.enqueueStream(List.of("个人定制类商品", "不支持七天无理由退货。"));
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        List<String> tokens = new ArrayList<>();
        ChatRun run = ChatRun.start("member-a", "u-synth");
        ChatResponse res = harness.orchestrator.chat(MEMBER,
                new ChatRequest("定制商品能七天无理由吗", "u-synth"),
                run,
                new ChatListener() {
                    @Override
                    public boolean enabled() {
                        return true;
                    }

                    @Override
                    public void progress(String text) {
                    }

                    @Override
                    public void token(String text) {
                        tokens.add(text);
                    }

                    @Override
                    public void cancelled() {
                    }
                });

        assertEquals(Boolean.TRUE, res.debug().get("streamedLive"));
        assertEquals("POLICY", res.intent());
        assertTrue(res.sources().contains("return-policy.md"));
        assertEquals("个人定制类商品不支持七天无理由退货。", res.reply());
        assertEquals(List.of("个人定制类商品", "不支持七天无理由退货。"), tokens);

        // 即使允许政策/商品综合，也不能伪造写操作成功结论
        ScriptedChatModel badClaimModel = new ScriptedChatModel();
        badClaimModel.enqueueToolCall("c2", "search_policy", "{\"question\":\"七天无理由怎么退\"}");
        badClaimModel.enqueueText("已提交退货，钱已退回原账户");
        Harness badHarness = Harness.withSpringAiModel(Props.llm(), badClaimModel);
        ChatResponse guarded = badHarness.orchestrator.chat(MEMBER, new ChatRequest("七天无理由怎么退", "u-guard"));
        assertFalse(guarded.reply().contains("钱已退回"));
        assertTrue(guarded.reply().contains("return-policy.md"));
    }

    @Test
    void multiTurnAnaphoricPolicyFollowUpAndSevenDayWindowAndComplaintHandoff() throws Exception {
        Harness harness = new Harness(Props.rules());

        ChatResponse first = harness.orchestrator.chat(MEMBER, new ChatRequest("秒杀规则是什么", "u-follow"));
        assertEquals("POLICY", first.intent());
        assertTrue(first.sources().contains("seckill-rules.md"));

        ChatResponse second = harness.orchestrator.chat(MEMBER, new ChatRequest("那能退吗", "u-follow"));
        assertEquals("POLICY", second.intent());
        assertFalse(second.sources().isEmpty());

        // 签收超过 7 天：无理由拒收（30605），质量问题允许生成审核确认卡
        harness.fakeStore.receiveTime = LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
                .minusDays(10)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));

        ChatResponse expiredNoReason = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货", "u-7d-exp"));
        assertNull(expiredNoReason.confirm());
        assertTrue(expiredNoReason.reply().contains("超过 7 天"));
        assertEquals(0, harness.fakeStore.applies.get());

        ChatResponse expiredDefect = harness.orchestrator.chat(MEMBER,
                new ChatRequest("给订单 " + ORDER + " 申请退货 收到有破损质量问题", "u-7d-defect"));
        assertNotNull(expiredDefect.confirm());
        assertTrue(expiredDefect.reply().contains("按质量问题提交审核"));

        // 投诉升级直转人工并写入带交接单号（HO-...）的审计记录
        harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER, "u-handoff"));
        ChatResponse handoff = harness.orchestrator.chat(MEMBER,
                new ChatRequest("我要打12315投诉你们", "u-handoff"));
        assertEquals("HUMAN", handoff.intent());
        assertTrue(handoff.reply().contains("HO-"));
        assertTrue(handoff.reply().contains("400-800-8820"));
        assertTrue(handoff.reply().contains(ORDER));
    }

    @Test
    void springAiPromptReceivesRememberedFactsFromPriorTurn() throws Exception {
        ScriptedChatModel chatModel = new ScriptedChatModel();
        chatModel.enqueueToolCall("c1", "search_products", "{\"keyword\":\"盖毯\"}");
        chatModel.enqueueText("店内「素织新疆长绒棉针织空调盖毯」现价 169.00 元。");
        chatModel.enqueueToolCall("c2", "get_product_detail", "{\"productId\":8}");
        chatModel.enqueueText("150x200cm 规格有货，200x230cm 暂缺货。");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        ChatResponse r1 = harness.orchestrator.chat(MEMBER, new ChatRequest("店里有盖毯吗多少钱", "u-mem"));
        assertEquals("PRODUCT_QUERY", r1.intent());

        ChatResponse r2 = harness.orchestrator.chat(MEMBER, new ChatRequest("都有什么规格有货吗", "u-mem"));
        assertEquals("PRODUCT_QUERY", r2.intent());
        assertTrue(r2.reply().contains("150x200cm"));

        Prompt secondTurnPrompt = chatModel.seenPrompts.get(2);
        String combinedSystem = secondTurnPrompt.getInstructions().stream()
                .map(Message::getText)
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(combinedSystem.contains("search_products"));
        assertTrue(combinedSystem.contains("素织新疆长绒棉针织空调盖毯"));
    }

    private static final class ScriptedChatModel implements ChatModel {
        private final ToolCallingManager toolCallingManager = ToolCallingManager.builder().build();
        private final Queue<org.springframework.ai.chat.model.ChatResponse> queue = new ArrayDeque<>();
        private final Queue<List<String>> streamedChunks = new ArrayDeque<>();
        private final List<Prompt> seenPrompts = new ArrayList<>();

        void enqueueToolCall(String id, String name, String argsJson) {
            AssistantMessage msg = new AssistantMessage("", Map.of(),
                    List.of(new AssistantMessage.ToolCall(id, "function", name, argsJson)));
            queue.add(new org.springframework.ai.chat.model.ChatResponse(List.of(new Generation(msg))));
        }

        void enqueueText(String text) {
            queue.add(new org.springframework.ai.chat.model.ChatResponse(
                    List.of(new Generation(new AssistantMessage(text)))));
        }

        void enqueueStream(List<String> chunks) {
            streamedChunks.add(chunks);
        }

        @Override
        public ChatOptions getDefaultOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public org.springframework.ai.chat.model.ChatResponse call(Prompt prompt) {
            seenPrompts.add(prompt);
            org.springframework.ai.chat.model.ChatResponse response = queue.poll();
            if (response == null) {
                response = new org.springframework.ai.chat.model.ChatResponse(
                        List.of(new Generation(new AssistantMessage(""))));
            }
            if (response.hasToolCalls() && ToolCallingChatOptions.isInternalToolExecutionEnabled(prompt.getOptions())) {
                ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
                if (result.returnDirect()) {
                    return org.springframework.ai.chat.model.ChatResponse.builder()
                            .generations(ToolExecutionResult.buildGenerations(result))
                            .build();
                }
                return call(new Prompt(result.conversationHistory(), prompt.getOptions()));
            }
            return response;
        }

        @Override
        public Flux<org.springframework.ai.chat.model.ChatResponse> stream(Prompt prompt) {
            seenPrompts.add(prompt);
            org.springframework.ai.chat.model.ChatResponse next = queue.peek();
            if (next != null && next.hasToolCalls()
                    && ToolCallingChatOptions.isInternalToolExecutionEnabled(prompt.getOptions())) {
                queue.poll();
                ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, next);
                return stream(new Prompt(result.conversationHistory(), prompt.getOptions()));
            }
            List<String> chunks = streamedChunks.poll();
            if (chunks != null) {
                return Flux.fromIterable(chunks)
                        .map(c -> new org.springframework.ai.chat.model.ChatResponse(
                                List.of(new Generation(new AssistantMessage(c)))));
            }
            org.springframework.ai.chat.model.ChatResponse single = queue.poll();
            if (single == null) {
                single = new org.springframework.ai.chat.model.ChatResponse(
                        List.of(new Generation(new AssistantMessage(""))));
            }
            return Flux.just(single);
        }
    }
}
