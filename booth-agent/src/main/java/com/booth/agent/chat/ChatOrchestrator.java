package com.booth.agent.chat;

import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.llm.LlmToolLoop;
import com.booth.agent.llm.LlmUnavailableException;
import com.booth.agent.llm.UseRuleFallback;
import com.booth.agent.session.ConversationMemory;
import com.booth.agent.session.SessionService;
import com.booth.agent.session.TurnResolver;
import com.booth.agent.trace.TraceService;
import com.booth.agent.write.WriteActionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
public class ChatOrchestrator {

    private final RuleChatService rules;
    private final LlmToolLoop llmToolLoop;
    private final BoothAgentProperties properties;
    private final SessionService sessionService;
    private final TraceService traceService;
    private final WriteActionService writeActionService;
    private final EntryOrderBinder entryOrderBinder;

    public ChatOrchestrator(RuleChatService rules, LlmToolLoop llmToolLoop,
                            BoothAgentProperties properties, SessionService sessionService,
                            TraceService traceService, WriteActionService writeActionService,
                            EntryOrderBinder entryOrderBinder) {
        this.rules = rules;
        this.llmToolLoop = llmToolLoop;
        this.properties = properties;
        this.sessionService = sessionService;
        this.traceService = traceService;
        this.writeActionService = writeActionService;
        this.entryOrderBinder = entryOrderBinder;
    }

    public ChatResponse chat(String bearerToken, ChatRequest request) {
        return chat(bearerToken, request, ChatRun.detached(), ChatListener.none());
    }

    public ChatResponse chat(String bearerToken, ChatRequest request, ChatRun run, ChatListener listener) {
        return chat(bearerToken, Tokens.bearer(bearerToken), request, run, listener);
    }

    public ChatResponse chat(String bearerToken, String memberKey, ChatRequest request, ChatRun run, ChatListener listener) {
        String token = Tokens.bearer(bearerToken);
        String resolvedKey = memberKey == null || memberKey.isBlank() ? token : memberKey;
        if (request == null || (!request.hasUserMessage() && !request.hasContextOrderSn())) {
            throw new ApiException(400, 40000, "请输入消息，或从订单页进入以关联订单");
        }
        String conversationId = request.conversationId() == null || request.conversationId().isBlank()
                ? UUID.randomUUID().toString().replace("-", "")
                : request.conversationId();
        ChatRun active = run == null ? ChatRun.detached() : run;
        ChatListener sink = listener == null ? ChatListener.none() : listener;
        long started = System.nanoTime();

        if (request.hasContextOrderSn() && !request.hasUserMessage()) {
            ChatResponse opened = entryOrderBinder.bindAndOpen(
                    token, resolvedKey, conversationId, request.contextOrderSn(), request.contextHint());
            return publish(resolvedKey, conversationId, EntryOrderBinder.BOOTSTRAP_USER_TEXT, active, sink, opened, started);
        }

        if (request.hasContextOrderSn()) {
            ChatResponse denied = entryOrderBinder.bindOnly(token, resolvedKey, conversationId, request.contextOrderSn());
            if (denied != null) {
                return publish(resolvedKey, conversationId, request.message(), active, sink, denied, started);
            }
        }

        ConversationMemory memory = sessionService.load(resolvedKey, conversationId);
        if (TurnResolver.returnFollowUp(request.message()) || TurnResolver.looksLikeTextConfirm(request.message())) {
            ChatResponse replay = sessionService.replayPending(resolvedKey, memory);
            if (replay != null) {
                return publish(resolvedKey, conversationId, request.message(), active, sink, replay, started);
            }
        }
        ChatResponse response;
        if (!properties.modelEnabled()) {
            response = rules.chat(token, resolvedKey, request, conversationId, active, sink);
        } else {
            try {
                response = llmToolLoop.chat(token, resolvedKey, request, conversationId, active, sink);
            } catch (LlmUnavailableException | UseRuleFallback exception) {
                if (exception instanceof LlmUnavailableException unavailable && unavailable.partialStreamed()) {
                    log.warn("流式生成中途失败且已推送部分内容，终止本次流: {}", exception.getMessage());
                    throw new ApiException(502, 50201, "大模型连接中断，请重新发送");
                }
                log.warn("改走规则分流: {}", exception.getMessage());
                ChatResponse fallback = rules.chat(token, resolvedKey, request, conversationId, active, sink);
                Map<String, Object> debug = new LinkedHashMap<>(fallback.debug());
                debug.put("llmFallback", true);
                debug.put("llmFallbackReason", exception.getMessage());
                response = new ChatResponse(fallback.reply(), fallback.intent(), fallback.conversationId(),
                        fallback.confirm(), fallback.sources(), debug);
            }
        }
        return publish(resolvedKey, conversationId, request.message(), active, sink, response, started);
    }

    public ChatResponse confirm(String bearerToken, ConfirmRequest request) {
        return writeActionService.confirm(bearerToken, request.ticketId());
    }

    public ChatResponse confirm(String bearerToken, String memberKey, ConfirmRequest request) {
        return writeActionService.confirm(bearerToken, memberKey, request.ticketId());
    }

    public ChatResponse discardConfirm(String bearerToken, ConfirmRequest request) {
        return writeActionService.discard(bearerToken, request.ticketId());
    }

    public ChatResponse discardConfirm(String bearerToken, String memberKey, ConfirmRequest request) {
        return writeActionService.discard(bearerToken, memberKey, request.ticketId());
    }

    private ChatResponse publish(String token, String conversationId, String userText, ChatRun run,
                                 ChatListener listener, ChatResponse response, long startedNanos) {
        if (!listener.enabled()) {
            return finish(token, conversationId, userText, response, startedNanos);
        }
        String reply = response.reply() == null ? "" : response.reply();
        boolean alreadyStreamed = response.debug() != null && Boolean.TRUE.equals(response.debug().get("streamedLive"));
        boolean preambleStreamed = response.debug() != null && Boolean.TRUE.equals(response.debug().get("preambleStreamed"));
        StringBuilder shown = new StringBuilder();
        boolean stopped = run.cancelled();
        if (alreadyStreamed) {
            shown.append(reply);
        } else if (!stopped) {
            if (preambleStreamed && !reply.isEmpty()) {
                listener.token("\n\n");
            }
            for (String piece : ReplyChunks.split(reply)) {
                if (run.cancelled()) {
                    stopped = true;
                    break;
                }
                listener.token(piece);
                shown.append(piece);
            }
        }
        if (stopped || run.cancelled()) {
            listener.cancelled();
            String visible = shown.isEmpty() ? "已取消，未提交售后。" : shown.toString();
            Map<String, Object> debug = new LinkedHashMap<>();
            if (response.debug() != null) {
                debug.putAll(response.debug());
            }
            debug.put("stoppedReason", "CANCELLED");
            ChatResponse partial = new ChatResponse(visible, response.intent(), conversationId,
                    null, List.of(), debug);
            return finish(token, conversationId, userText, partial, startedNanos);
        }
        return finish(token, conversationId, userText, response, startedNanos);
    }

    private ChatResponse finish(String token, String conversationId, String userText, ChatResponse response,
                                long startedNanos) {
        sessionService.remember(token, conversationId, userText, response);
        ConversationMemory memory = sessionService.load(token, conversationId);
        Map<String, Object> debug = new LinkedHashMap<>();
        if (response.debug() != null) {
            debug.putAll(response.debug());
        }
        if (memory != null) {
            debug.put("sessionStep", memory.step().name());
            debug.put("sessionTurns", memory.turns().size() / 2);
            if (memory.summary() != null && !memory.summary().isBlank()) {
                debug.put("sessionSummary", true);
            }
            if (memory.orderSn() != null) {
                debug.put("rememberedOrderSn", memory.orderSn());
            }
        }
        ChatResponse done = new ChatResponse(response.reply(), response.intent(), conversationId,
                response.confirm(), response.sources(), debug);
        traceService.recordChat(token, done, startedNanos);
        return done;
    }
}
