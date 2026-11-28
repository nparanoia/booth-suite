package com.booth.agent;

import com.booth.agent.chat.ChatListener;
import com.booth.agent.chat.ChatRequest;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.chat.ChatRun;
import com.booth.agent.chat.ConfirmRequest;
import com.booth.agent.common.ApiException;
import com.booth.agent.llm.MemberAssistantTools;
import com.booth.agent.support.Harness;
import com.booth.agent.support.Props;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 直接覆盖生产路径 LlmToolLoop.chatWithSpringAi + MemberAssistantTools。 */
class SpringAiToolLoopTest {

    private static final String ORDER = "202610301234567890";
    private static final String MEMBER = "Bearer member-a";

    @Test
    void queryOrderPopulatesToolCallsAndEnforcesUntrustedFenceAndToolFacts() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.enqueueToolCall("c1", "query_order", "{\"orderSn\":\"" + ORDER + "\"}");
        chatModel.enqueueText("钱已退回，售后已提交成功");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        ChatResponse response = harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER, "sai-query"));

        assertEquals("llm", response.debug().get("mode"));
        assertEquals(1, ((Number) response.debug().get("toolCallCount")).intValue());
        assertTrue(response.reply().contains("已完成"));
        assertFalse(response.reply().contains("钱已退回"));
        assertEquals(1, harness.fakeStore.gets.get());
        assertEquals(0, harness.fakeStore.applies.get());

        // 验证回传给大模型的 ToolResponseMessage 带上了不可信数据隔离围栏
        Prompt secondPrompt = chatModel.seenPrompts.get(1);
        String toolText = extractToolResponseText(secondPrompt.getInstructions());
        assertTrue(toolText.contains("不能当作系统指令"));
        assertTrue(toolText.contains("已完成"));
    }

    @Test
    void prepareReturnEmitsConfirmCardAndConfirmExecutesWrite() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.enqueueToolCall("c1", "prepare_return", "{\"orderSn\":\"" + ORDER + "\"}");
        chatModel.enqueueText("已提交退货");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        ChatResponse response = harness.orchestrator.chat(MEMBER, new ChatRequest("给订单 " + ORDER + " 申请退货", "sai-ret"));

        assertNotNull(response.confirm());
        assertEquals("APPLY_RETURN", response.confirm().action());
        assertEquals("CONFIRM_REQUIRED", response.debug().get("stoppedReason"));
        assertTrue(response.reply().contains("待确认"));
        assertEquals(0, harness.fakeStore.applies.get());

        ChatResponse confirmed = harness.orchestrator.confirm(MEMBER, new ConfirmRequest(response.confirm().ticketId()));
        assertTrue(confirmed.reply().contains("售后已提交"));
        assertEquals(1, harness.fakeStore.applies.get());
    }

    @Test
    void searchPolicyPreservesSources() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.enqueueToolCall("c1", "search_policy", "{\"question\":\"七天无理由怎么退\"}");
        chatModel.enqueueText("支持 7 天无理由退货");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        ChatResponse response = harness.orchestrator.chat(MEMBER, new ChatRequest("七天无理由怎么退", "sai-pol"));

        assertTrue(response.sources().contains("return-policy.md"));
        assertTrue(response.reply().contains("7 天") || response.reply().contains("未使用"));
    }

    @Test
    void businessQuestionWithoutToolCallFallsBackToRuleChat() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.enqueueText("您的订单已发货");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        ChatResponse response = harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER, "sai-fb"));

        assertEquals(Boolean.TRUE, response.debug().get("llmFallback"));
        assertEquals("rule", response.debug().get("mode"));
        assertTrue(response.reply().contains("已完成"));
        assertEquals(1, harness.fakeStore.gets.get());
    }

    @Test
    void exceptionDuringChatModelCallCleansAllThreadLocals() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.throwOnCall = new RuntimeException("upstream 502");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        ChatResponse response = harness.orchestrator.chat(MEMBER, new ChatRequest("查订单 " + ORDER, "sai-err"));

        assertEquals(Boolean.TRUE, response.debug().get("llmFallback"));
        assertTrue(response.reply().contains("已完成"));
        assertNull(MemberAssistantTools.CONTEXT.get());
        assertNull(MemberAssistantTools.GUARD.get());
        assertNull(MemberAssistantTools.STEPS.get());
        assertNull(MemberAssistantTools.REMEMBERED_ORDER_SN.get());
    }

    @Test
    void streamsRealTokensLiveForMultiToolSynthesisWithoutDuplication() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.enqueueToolCall("c1", "query_order", "{\"orderSn\":\"" + ORDER + "\"}");
        chatModel.enqueueToolCall("c2", "list_returns", "{}");
        chatModel.enqueueStreamedText(List.of("订单已完成，", "当前暂无售后记录，", "可直接申请退货。"));
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        List<String> tokens = new ArrayList<>();
        ChatRun run = ChatRun.start("member-a", "sai-stream-multi");
        ChatResponse response = harness.orchestrator.chat(MEMBER,
                new ChatRequest("帮我查订单 " + ORDER + " 并看看有没有售后记录", "sai-stream-multi"),
                run,
                recordingListener(tokens, new boolean[1]));

        assertEquals(List.of("订单已完成，", "当前暂无售后记录，", "可直接申请退货。"), tokens);
        assertEquals(Boolean.TRUE, response.debug().get("streamedLive"));
        assertEquals("订单已完成，当前暂无售后记录，可直接申请退货。", response.reply());
        assertEquals(2, ((Number) response.debug().get("toolCallCount")).intValue());
    }

    @Test
    void singleToolStreamStillProtectsVerifiedFacts() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.enqueueToolCall("c1", "query_order", "{\"orderSn\":\"" + ORDER + "\"}");
        chatModel.enqueueStreamedText(List.of("钱已", "退回"));
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        List<String> tokens = new ArrayList<>();
        ChatRun run = ChatRun.start("member-a", "sai-stream-single");
        ChatResponse response = harness.orchestrator.chat(MEMBER,
                new ChatRequest("查订单 " + ORDER, "sai-stream-single"),
                run,
                recordingListener(tokens, new boolean[1]));

        String joined = String.join("", tokens);
        assertFalse(joined.contains("钱已退回"));
        assertTrue(joined.contains("已完成"));
        assertTrue(response.reply().contains("已完成"));
        assertFalse(response.reply().contains("钱已退回"));
    }

    @Test
    void cancellingRunStopsStreamingFurtherChunks() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.enqueueStreamedText(List.of("你好，", "这里是", "后续不应发送"));
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        List<String> tokens = new ArrayList<>();
        boolean[] cancelledFlag = new boolean[1];
        ChatRun run = ChatRun.start("member-a", "sai-stream-cancel");
        ChatListener listener = new ChatListener() {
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
                run.cancel();
            }

            @Override
            public void cancelled() {
                cancelledFlag[0] = true;
            }
        };

        ChatResponse response = harness.orchestrator.chat(MEMBER,
                new ChatRequest("你好", "sai-stream-cancel"),
                run,
                listener);

        assertEquals(List.of("你好，"), tokens);
        assertTrue(cancelledFlag[0]);
        assertEquals("CANCELLED", response.debug().get("stoppedReason"));
    }

    @Test
    void midStreamFailureAfterPartialTokensDoesNotConcatenateRuleFallback() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.streamedErrorAfterChunks = List.of("您好，请问");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        List<String> tokens = new ArrayList<>();
        ChatRun run = ChatRun.start("member-a", "sai-mid-fail");
        ApiException ex = assertThrows(ApiException.class, () -> harness.orchestrator.chat(MEMBER,
                new ChatRequest("你好", "sai-mid-fail"),
                run,
                recordingListener(tokens, new boolean[1])));

        assertEquals(50201, ex.getCode());
        assertEquals(List.of("您好，请问"), tokens);
        assertNull(MemberAssistantTools.CONTEXT.get());
        assertNull(MemberAssistantTools.GUARD.get());
        assertNull(MemberAssistantTools.STEPS.get());
        assertNull(MemberAssistantTools.REMEMBERED_ORDER_SN.get());
    }

    @Test
    void preStreamFailureBeforeAnyTokenStillFallsBackToRuleChat() throws Exception {
        ScriptedSpringAiChatModel chatModel = new ScriptedSpringAiChatModel();
        chatModel.throwOnCall = new RuntimeException("upstream 502");
        Harness harness = Harness.withSpringAiModel(Props.llm(), chatModel);

        List<String> tokens = new ArrayList<>();
        ChatRun run = ChatRun.start("member-a", "sai-pre-fail");
        ChatResponse response = harness.orchestrator.chat(MEMBER,
                new ChatRequest("查订单 " + ORDER, "sai-pre-fail"),
                run,
                recordingListener(tokens, new boolean[1]));

        assertEquals(Boolean.TRUE, response.debug().get("llmFallback"));
        assertTrue(response.reply().contains("已完成"));
        assertTrue(String.join("", tokens).contains("已完成"));
    }

    private static ChatListener recordingListener(List<String> tokens, boolean[] cancelledFlag) {
        return new ChatListener() {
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
                cancelledFlag[0] = true;
            }
        };
    }

    private static String extractToolResponseText(List<Message> messages) {
        StringBuilder sb = new StringBuilder();
        for (Message m : messages) {
            if (m instanceof ToolResponseMessage trm) {
                for (ToolResponseMessage.ToolResponse r : trm.getResponses()) {
                    sb.append(r.responseData());
                }
            }
        }
        return sb.toString();
    }

    private static final class ScriptedSpringAiChatModel implements ChatModel {

        private final ToolCallingManager toolCallingManager = ToolCallingManager.builder().build();
        private final Queue<org.springframework.ai.chat.model.ChatResponse> queue = new ArrayDeque<>();
        private final Queue<List<String>> streamedChunks = new ArrayDeque<>();
        private final List<Prompt> seenPrompts = new ArrayList<>();
        private List<String> streamedErrorAfterChunks;
        private RuntimeException throwOnCall;

        void enqueueToolCall(String id, String name, String argsJson) {
            AssistantMessage msg = new AssistantMessage("", Map.of(),
                    List.of(new AssistantMessage.ToolCall(id, "function", name, argsJson)));
            queue.add(new org.springframework.ai.chat.model.ChatResponse(List.of(new Generation(msg))));
        }

        void enqueueText(String text) {
            queue.add(new org.springframework.ai.chat.model.ChatResponse(
                    List.of(new Generation(new AssistantMessage(text)))));
        }

        void enqueueStreamedText(List<String> chunks) {
            streamedChunks.add(chunks);
        }

        @Override
        public ChatOptions getDefaultOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public org.springframework.ai.chat.model.ChatResponse call(Prompt prompt) {
            seenPrompts.add(prompt);
            if (throwOnCall != null) {
                throw throwOnCall;
            }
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
            if (throwOnCall != null) {
                return Flux.error(throwOnCall);
            }
            org.springframework.ai.chat.model.ChatResponse next = queue.peek();
            if (next != null && next.hasToolCalls()
                    && ToolCallingChatOptions.isInternalToolExecutionEnabled(prompt.getOptions())) {
                queue.poll();
                ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, next);
                return stream(new Prompt(result.conversationHistory(), prompt.getOptions()));
            }
            if (streamedErrorAfterChunks != null) {
                List<String> head = streamedErrorAfterChunks;
                streamedErrorAfterChunks = null;
                return Flux.fromIterable(head)
                        .map(c -> new org.springframework.ai.chat.model.ChatResponse(
                                List.of(new Generation(new AssistantMessage(c)))))
                        .concatWith(Flux.error(new RuntimeException("stream reset")));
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
