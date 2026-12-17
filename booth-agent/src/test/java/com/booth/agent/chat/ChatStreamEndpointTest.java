package com.booth.agent.chat;

import com.booth.agent.common.ApiException;
import com.booth.agent.config.AppConfig;
import com.booth.agent.governance.RequestDedupGuard;
import com.booth.agent.governance.UserRateLimiter;
import com.booth.agent.security.MemberAuthService;
import com.booth.agent.security.MemberPrincipal;
import com.booth.agent.support.InMemoryConfirmStore;
import com.booth.agent.trace.TraceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ChatController.class)
@Import({AppConfig.class, RunRegistry.class})
class ChatStreamEndpointTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ChatOrchestrator chatOrchestrator;

    @MockitoBean
    private TraceService traceService;

    @MockitoBean
    private UserRateLimiter rateLimiter;

    @MockitoBean
    private MemberAuthService memberAuthService;

    @BeforeEach
    void allowAuthAndRate() {
        when(memberAuthService.requireMember("Bearer member-a"))
                .thenReturn(new MemberPrincipal(1001L, "alice", "member-a"));
        when(rateLimiter.acquire(anyString())).thenReturn(UserRateLimiter.Lease.NOOP);
    }

    @Test
    void streamEmitsProgressBeforeBody() throws Exception {
        when(chatOrchestrator.chat(anyString(), anyString(), any(ChatRequest.class), any(ChatRun.class), any(ChatListener.class)))
                .thenAnswer(invocation -> {
                    ChatListener listener = invocation.getArgument(4);
                    listener.progress("正在查订单");
                    listener.token("已完成");
                    return new ChatResponse("已完成", "ORDER_QUERY", "conv-sse", null, List.of(), Map.of());
                });

        MvcResult started = mockMvc.perform(post("/app/chat/stream")
                        .header("Authorization", "Bearer member-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"查订单 202610301234567890\",\"conversationId\":\"conv-sse\"}"))
                .andExpect(request().asyncStarted())
                .andReturn();

        String body = new String(mockMvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        int progress = body.indexOf("正在查订单");
        int token = body.indexOf("已完成");
        if (progress < 0 || token < progress) {
            throw new AssertionError(body);
        }
        verify(rateLimiter).acquire("m:1001");
    }

    @Test
    void confirmAndDiscardEndpointsDelegateToOrchestratorWithStableMemberKey() throws Exception {
        when(chatOrchestrator.confirm(anyString(), eq("m:1001"), any(ConfirmRequest.class)))
                .thenReturn(new ChatResponse("售后已提交", "AFTER_SALE", "conv-1", null, List.of(), Map.of()));
        when(chatOrchestrator.discardConfirm(anyString(), eq("m:1001"), any(ConfirmRequest.class)))
                .thenReturn(new ChatResponse("已取消本次操作", "CHITCHAT", "conv-1", null, List.of(), Map.of("discarded", true)));

        mockMvc.perform(post("/app/chat/confirm")
                        .header("Authorization", "Bearer member-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ticketId\":\"tk-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.reply").value("售后已提交"));

        mockMvc.perform(post("/app/chat/confirm/discard")
                        .header("Authorization", "Bearer member-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ticketId\":\"tk-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.debug.discarded").value(true));
    }

    @Test
    void unauthenticatedTokenIsRejectedBeforeRateLimitOrOrchestrator() throws Exception {
        when(memberAuthService.requireMember("Bearer forged"))
                .thenThrow(new ApiException(401, 40100, "未登录或登录已过期"));

        mockMvc.perform(post("/app/chat")
                        .header("Authorization", "Bearer forged")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"你好\",\"conversationId\":\"c1\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40100));

        verifyNoInteractions(rateLimiter, chatOrchestrator);
    }

    @Test
    void duplicateMessageWithinDedupWindowReturns429() {
        MemberAuthService auth = mock(MemberAuthService.class);
        when(auth.requireMember("Bearer member-a"))
                .thenReturn(new MemberPrincipal(1001L, "alice", "member-a"));
        when(chatOrchestrator.chat(anyString(), eq("m:1001"), any(ChatRequest.class), any(), any()))
                .thenReturn(new ChatResponse("ok", "CHITCHAT", "c1", null, List.of(), Map.of()));
        RequestDedupGuard dedup = new RequestDedupGuard(5, new InMemoryConfirmStore());
        ChatController controller = new ChatController(
                chatOrchestrator,
                new RunRegistry(),
                traceService,
                Runnable::run,
                rateLimiter,
                auth,
                dedup);

        controller.chat("Bearer member-a", new ChatRequest("查订单 12345678", "c1"));
        ApiException dup = assertThrows(ApiException.class, () ->
                controller.chat("Bearer member-a", new ChatRequest("查订单 12345678", "c1")));
        assertEquals(429, dup.getHttpStatus());
        assertEquals(42903, dup.getCode());
    }

    @Test
    void streamReleasesLeaseAndRunWhenExecutorRejects() {
        AtomicInteger closed = new AtomicInteger();
        RunRegistry localRuns = new RunRegistry();
        MemberAuthService auth = mock(MemberAuthService.class);
        when(auth.requireMember("Bearer member-reject"))
                .thenReturn(new MemberPrincipal(2002L, "bob", "member-reject"));
        Executor rejectingExecutor = task -> {
            throw new TaskRejectedException("queue full");
        };
        ChatController controller = new ChatController(
                chatOrchestrator,
                localRuns,
                traceService,
                rejectingExecutor,
                token -> closed::incrementAndGet,
                auth,
                (RequestDedupGuard) null);

        assertThrows(TaskRejectedException.class, () ->
                controller.stream("Bearer member-reject", new ChatRequest("查订单", "conv-reject")));
        assertEquals(1, closed.get());
        assertFalse(localRuns.cancel("m:2002", "non-existent"));
    }
}
