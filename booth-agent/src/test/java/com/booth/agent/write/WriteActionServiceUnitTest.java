package com.booth.agent.write;

import com.booth.agent.chat.ChatResponse;
import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.session.SessionService;
import com.booth.agent.store.StoreApi;
import com.booth.agent.support.InMemoryConfirmStore;
import com.booth.agent.support.Props;
import com.booth.agent.trace.TraceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WriteActionServiceUnitTest {

    private static final String MEMBER_KEY = "m:1001";
    private static final String BEARER = "Bearer tok-1";
    private static final String ORDER = "202610301234567890";

    private final ObjectMapper mapper = JsonMapper.builder()
            .addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();

    private InMemoryConfirmStore store;
    private ConfirmService confirmService;
    private WriteActionRepository repository;
    private StoreApi storeApi;
    private SessionService sessionService;
    private TraceService traceService;
    private WriteCircuitState circuitState;
    private WriteActionService service;

    @BeforeEach
    void setUp() {
        BoothAgentProperties props = Props.rules();
        store = new InMemoryConfirmStore();
        confirmService = new ConfirmService(store, mapper, props);
        repository = mock(WriteActionRepository.class);
        storeApi = mock(StoreApi.class);
        sessionService = new SessionService(store, mapper, confirmService);
        traceService = mock(TraceService.class);
        circuitState = new WriteCircuitState(props, store);
        service = new WriteActionService(confirmService, repository, storeApi, sessionService, traceService,
                circuitState, mapper);
    }

    @Test
    void unavailableErrorEntersNeedReconcile() {
        ConfirmTicket ticket = confirmService.create(
                MEMBER_KEY, "APPLY_RETURN", ORDER, 1001L, "七天无理由", "desc", "c1");
        WriteActionRecord pending = new WriteActionRecord(
                10L, ticket.ticketId(), ticket.memberTokenHash(), "APPLY_RETURN", ticket.paramFingerprint(),
                ORDER, 1001L, "c1", "{\"reason\":\"七天无理由\"}", WriteActionStatus.PENDING,
                0, 3, null, null, Instant.now(), Instant.now(), null);

        when(repository.findByTicketId(ticket.ticketId())).thenReturn(Optional.empty());
        when(repository.insertPending(any(), any(), any(), any(), any(), any(), any(), any(), anyInt()))
                .thenReturn(pending);
        when(storeApi.applyReturn(eq("tok-1"), eq(ORDER), any()))
                .thenThrow(ToolExecutionException.booth(ToolErrorKind.UNAVAILABLE, 502, "商城暂时不可用"));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.confirm(BEARER, MEMBER_KEY, ticket.ticketId()));
        assertEquals(502, ex.getHttpStatus());
        verify(repository).markFailed(eq(10L), eq("商城暂时不可用"), eq(true));
    }

    @Test
    void reconcileProbeTransientFailureDoesNotDowngradeToFailedOrIncrementAttempts() {
        String memberHash = Tokens.identityHash(MEMBER_KEY);
        WriteActionRecord needReconcile = new WriteActionRecord(
                11L, "tk-rec", memberHash, "CANCEL_ORDER", "fp",
                ORDER, null, "c1", "{}", WriteActionStatus.NEED_RECONCILE,
                1, 3, "商城暂时不可用", null, Instant.now(), Instant.now(), null);

        when(repository.findByTicketId("tk-rec")).thenReturn(Optional.of(needReconcile));
        when(repository.claimForReconcile(11L)).thenReturn(true);
        when(storeApi.getOrder("tok-1", ORDER))
                .thenThrow(ToolExecutionException.booth(ToolErrorKind.UNAVAILABLE, 503, "商城暂时不可用"));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.confirm(BEARER, MEMBER_KEY, "tk-rec"));
        assertEquals(502, ex.getHttpStatus());
        verify(repository).releaseBackToReconcile(eq(11L), anyString());
        verify(repository, never()).markFailed(anyLong(), anyString(), eq(false));
    }

    @Test
    void duplicateKeyOnInsertPreservesConfirmTicketInRedis() {
        ConfirmTicket ticket = confirmService.create(
                MEMBER_KEY, "APPLY_RETURN", ORDER, 1001L, "七天无理由", "desc", "c1");
        when(repository.findByTicketId(ticket.ticketId())).thenReturn(Optional.empty());
        when(repository.insertPending(any(), any(), any(), any(), any(), any(), any(), any(), anyInt()))
                .thenThrow(new DuplicateKeyException("conflict"));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.confirm(BEARER, MEMBER_KEY, ticket.ticketId()));
        assertEquals(40901, ex.getCode());
        assertNotNull(confirmService.require(MEMBER_KEY, ticket.ticketId()));
    }

    @Test
    void successReplayBypassesOpenWriteCircuitBreaker() {
        String memberHash = Tokens.identityHash(MEMBER_KEY);
        WriteActionRecord successRow = new WriteActionRecord(
                12L, "tk-done", memberHash, "CANCEL_ORDER", "fp",
                ORDER, null, "c1", "{}", WriteActionStatus.SUCCESS,
                1, 3, null, ORDER, Instant.now(), Instant.now(), null);

        when(repository.findByTicketId("tk-done")).thenReturn(Optional.of(successRow));
        circuitState.setOpen(true);

        ChatResponse replay = service.confirm(BEARER, MEMBER_KEY, "tk-done");
        assertTrue(Boolean.TRUE.equals(replay.debug().get("idempotentReplay")));
        assertTrue(replay.reply().contains(ORDER));
    }
}
