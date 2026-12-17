package com.booth.agent.chat;

import com.booth.agent.common.ApiException;
import com.booth.agent.common.Result;
import com.booth.agent.governance.RequestDedupGuard;
import com.booth.agent.governance.UserRateLimiter;
import com.booth.agent.llm.LlmProviderRegistry;
import com.booth.agent.security.MemberAuthService;
import com.booth.agent.security.MemberPrincipal;
import com.booth.agent.trace.TraceService;
import com.booth.agent.trace.TurnTrace;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

@Tag(name = "智能客服")
@RestController
@RequestMapping("/app/chat")
public class ChatController {

    private final ChatOrchestrator chatOrchestrator;
    private final RunRegistry runs;
    private final TraceService traceService;
    private final Executor chatStreamExecutor;
    private final UserRateLimiter rateLimiter;
    private final MemberAuthService memberAuthService;
    private final RequestDedupGuard dedupGuard;
    private final LlmProviderRegistry providerRegistry;

    @Autowired
    public ChatController(ChatOrchestrator chatOrchestrator, RunRegistry runs, TraceService traceService,
                          @Qualifier("chatStreamExecutor") Executor chatStreamExecutor,
                          UserRateLimiter rateLimiter, MemberAuthService memberAuthService,
                          ObjectProvider<RequestDedupGuard> dedupGuardProvider,
                          ObjectProvider<LlmProviderRegistry> providerRegistryProvider) {
        this(chatOrchestrator, runs, traceService, chatStreamExecutor, rateLimiter, memberAuthService,
                dedupGuardProvider == null ? null : dedupGuardProvider.getIfAvailable(),
                providerRegistryProvider == null ? null : providerRegistryProvider.getIfAvailable());
    }

    public ChatController(ChatOrchestrator chatOrchestrator, RunRegistry runs, TraceService traceService,
                          @Qualifier("chatStreamExecutor") Executor chatStreamExecutor,
                          UserRateLimiter rateLimiter, MemberAuthService memberAuthService,
                          RequestDedupGuard dedupGuard) {
        this(chatOrchestrator, runs, traceService, chatStreamExecutor, rateLimiter, memberAuthService,
                dedupGuard, null);
    }

    public ChatController(ChatOrchestrator chatOrchestrator, RunRegistry runs, TraceService traceService,
                          @Qualifier("chatStreamExecutor") Executor chatStreamExecutor,
                          UserRateLimiter rateLimiter, MemberAuthService memberAuthService,
                          RequestDedupGuard dedupGuard, LlmProviderRegistry providerRegistry) {
        this.chatOrchestrator = chatOrchestrator;
        this.runs = runs;
        this.traceService = traceService;
        this.chatStreamExecutor = chatStreamExecutor;
        this.rateLimiter = rateLimiter;
        this.memberAuthService = memberAuthService;
        this.dedupGuard = dedupGuard;
        this.providerRegistry = providerRegistry;
    }

    @Operation(summary = "可用大模型渠道列表", description = "仅返回公开渠道名、模型选项和当前激活渠道，不暴露密钥。")
    @GetMapping("/models")
    public Result<Map<String, Object>> models() {
        if (providerRegistry == null) {
            return Result.ok(Map.of(
                    "enabled", false,
                    "activeProvider", "",
                    "activeModel", "",
                    "fallbackEnabled", true,
                    "providers", List.of()
            ));
        }
        return Result.ok(providerRegistry.publicCatalog());
    }

    @Operation(summary = "对话", description = "Authorization: Bearer {会员登录 token}，与 booth-cloud 网关同一套令牌")
    @PostMapping
    public Result<ChatResponse> chat(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                     @Valid @RequestBody ChatRequest request) {
        MemberPrincipal member = memberAuthService.requireMember(authorization);
        String memberKey = member.memberKey();
        try (UserRateLimiter.Lease ignored = rateLimiter.acquire(memberKey)) {
            if (dedupGuard != null) {
                dedupGuard.checkDuplicate(memberKey, request.conversationId(), request.message());
            }
            return Result.ok(chatOrchestrator.chat("Bearer " + member.token(), memberKey, request,
                    ChatRun.detached(), ChatListener.none()));
        }
    }

    @Operation(summary = "流式对话", description = "SSE。先推 progress（正在查订单 / 正在检索），再推 token，最后 done。断开连接会取消后续生成。")
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                             @Valid @RequestBody ChatRequest request) {
        MemberPrincipal member = memberAuthService.requireMember(authorization);
        String memberKey = member.memberKey();
        UserRateLimiter.Lease lease = rateLimiter.acquire(memberKey);
        ChatRun run = null;
        try {
            if (dedupGuard != null) {
                dedupGuard.checkDuplicate(memberKey, request.conversationId(), request.message());
            }
            String conversationId = request.conversationId() == null || request.conversationId().isBlank()
                    ? java.util.UUID.randomUUID().toString().replace("-", "")
                    : request.conversationId();
            ChatRequest fixed = new ChatRequest(request.message(), conversationId,
                    request.contextOrderSn(), request.contextHint(), request.provider(), request.model());
            run = runs.start(memberKey, conversationId);
            ChatRun activeRun = run;
            SseEmitter emitter = new SseEmitter(120_000L);
            emitter.onTimeout(() -> {
                activeRun.cancel();
                lease.close();
            });
            emitter.onError(error -> {
                activeRun.cancel();
                lease.close();
            });
            chatStreamExecutor.execute(() -> {
                SseChatListener listener = new SseChatListener(emitter, activeRun);
                try {
                    listener.started();
                    ChatResponse response = chatOrchestrator.chat(
                            "Bearer " + member.token(), memberKey, fixed, activeRun, listener);
                    if (!activeRun.cancelled()) {
                        listener.done(response);
                    }
                    completeQuietly(emitter);
                } catch (ApiException exception) {
                    listener.failed(exception.getMessage());
                    completeQuietly(emitter);
                } catch (Exception exception) {
                    listener.failed("系统繁忙");
                    completeQuietly(emitter);
                } finally {
                    runs.finish(activeRun.id());
                    lease.close();
                }
            });
            return emitter;
        } catch (RuntimeException exception) {
            if (run != null) {
                runs.finish(run.id());
            }
            lease.close();
            throw exception;
        }
    }

    @Operation(summary = "取消进行中的流式对话", description = "停止后续生成；已直写成功的商城操作不会回滚")
    @PostMapping("/cancel")
    public Result<Map<String, Object>> cancel(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                              @Valid @RequestBody CancelRequest request) {
        MemberPrincipal member = memberAuthService.requireMember(authorization);
        boolean cancelled = runs.cancel(member.memberKey(), request.runId());
        return Result.ok(Map.of("cancelled", cancelled));
    }

    @Operation(summary = "确认写操作", description = "点击确认卡后执行退货/取消/改地址，不经过大模型，基于一次性 ticketId 幂等。")
    @PostMapping("/confirm")
    public Result<ChatResponse> confirm(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                        @Valid @RequestBody ConfirmRequest request) {
        MemberPrincipal member = memberAuthService.requireMember(authorization);
        String memberKey = member.memberKey();
        try (UserRateLimiter.Lease ignored = rateLimiter.acquire(memberKey)) {
            return Result.ok(chatOrchestrator.confirm("Bearer " + member.token(), memberKey, request));
        }
    }

    @Operation(summary = "放弃确认单", description = "用户在确认卡点击取消时销毁待确认票并清理会话待确认状态。")
    @PostMapping("/confirm/discard")
    public Result<ChatResponse> discardConfirm(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody ConfirmRequest request) {
        MemberPrincipal member = memberAuthService.requireMember(authorization);
        String memberKey = member.memberKey();
        try (UserRateLimiter.Lease ignored = rateLimiter.acquire(memberKey)) {
            return Result.ok(chatOrchestrator.discardConfirm("Bearer " + member.token(), memberKey, request));
        }
    }

    @Operation(summary = "查看会话轨迹", description = "按 conversationId 看这一轮走了哪个工具。参数摘要里的令牌和手机号已打码。")
    @GetMapping("/traces")
    public Result<List<TurnTrace>> traces(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                          @RequestParam String conversationId) {
        MemberPrincipal member = memberAuthService.requireMember(authorization);
        return Result.ok(traceService.find(member.memberKey(), conversationId));
    }

    private static void completeQuietly(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // 客户端已经断开时，complete 可能再次失败
        }
    }
}
