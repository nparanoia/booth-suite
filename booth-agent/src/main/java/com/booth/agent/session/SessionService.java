package com.booth.agent.session;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.booth.agent.audit.ChatTranscriptRepository;
import com.booth.agent.audit.ConfirmAuditRepository;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.chat.ChatViews;
import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.confirm.ConfirmStore;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.intent.IntentType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 最近 10 轮原文和当前步骤放在同一套存储里。更早的轮次压成摘要。测试用内存，运行时是 Redis。
 */
@Slf4j
@Service
public class SessionService {

    public static final int WINDOW = 10;
    private static final Duration AUDIT_TTL = Duration.ofDays(7);
    private static final String SESSION_PREFIX = "booth:agent:session:";
    private static final String LOCK_PREFIX = "booth:agent:lock:session:";
    private static final String AUDIT_PREFIX = "booth:agent:audit:";
    private static final Duration LOCK_TTL = Duration.ofSeconds(3);
    private static final long LOCK_WAIT_MS = 500L;
    private static final int STRIPE_COUNT = 256;
    private static final int TEXT_LIMIT = 500;

    private final ConfirmStore store;
    private final ObjectMapper objectMapper;
    private final ConfirmService confirmService;
    private final ConfirmAuditRepository auditRepository;
    private final ChatTranscriptRepository transcriptRepository;
    private final BoothAgentProperties properties;
    private final Object[] stripes = initStripes();

    public SessionService(ConfirmStore store, ObjectMapper objectMapper, ConfirmService confirmService) {
        this(store, objectMapper, confirmService, null, null, null);
    }

    @Autowired
    public SessionService(ConfirmStore store, ObjectMapper objectMapper, ConfirmService confirmService,
                          ConfirmAuditRepository auditRepository,
                          ChatTranscriptRepository transcriptRepository,
                          BoothAgentProperties properties) {
        this.store = store;
        this.objectMapper = objectMapper;
        this.confirmService = confirmService;
        this.auditRepository = auditRepository;
        this.transcriptRepository = transcriptRepository;
        this.properties = properties;
    }

    public ConversationMemory load(String memberToken, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return null;
        }
        String json = store.get(sessionKey(memberToken, conversationId));
        if (json == null) {
            return null;
        }
        ConversationMemory memory = read(json, ConversationMemory.class);
        if (!Tokens.identityHash(memberToken).equals(memory.memberHash())) {
            return null;
        }
        Duration idle = sessionIdle();
        if (memory.touchedAt() != null && memory.touchedAt().plus(idle).isBefore(Instant.now())) {
            ConversationMemory reset = memory.resetAfterIdle();
            store.save(sessionKey(memberToken, conversationId), write(reset), idle);
            return reset;
        }
        return memory;
    }

    public ChatResponse replayPending(String memberToken, ConversationMemory memory) {
        if (memory == null || memory.step() != ConversationStep.AWAIT_CONFIRM || memory.ticketId() == null) {
            return null;
        }
        ConfirmTicket ticket;
        try {
            ticket = confirmService.require(memberToken, memory.ticketId());
        } catch (ApiException exception) {
            if (exception.getCode() == 40001 || exception.getCode() == 40002) {
                return null;
            }
            throw exception;
        }
        String summary;
        String intent;
        if ("CANCEL_ORDER".equals(ticket.action())) {
            summary = "上一张确认卡还在，待付款订单 " + ticket.orderSn()
                    + " 还没有取消。确认后才会提交到商城。";
            intent = IntentType.CANCEL_ORDER.name();
        } else if ("CHANGE_ADDRESS".equals(ticket.action())) {
            summary = "上一张确认卡还在，订单 " + ticket.orderSn()
                    + " 的改地址尚未提交。确认后才会写到商城。";
            intent = IntentType.CHANGE_ADDRESS.name();
        } else {
            summary = "【售后·步骤3/3 待确认】上一张确认卡还在，订单 " + ticket.orderSn() + " 的明细 "
                    + ticket.orderItemId() + " 还没有提交。确认后才会提交到商城。";
            intent = IntentType.AFTER_SALE.name();
        }
        ChatResponse.ConfirmCard card = new ChatResponse.ConfirmCard(
                ticket.ticketId(), ticket.action(), ticket.orderSn(), ticket.orderItemId(), ticket.reason(), summary);
        return ChatViews.build("rule", intent, memory.conversationId(),
                summary + "\n为避免误操作，请点击下方确认卡中的「确认提交」按钮完成办理，或点击「取消」放弃。",
                card, List.of(), List.of(), "CONFIRM_REQUIRED");
    }

    public void remember(String memberToken, String conversationId, String userText, ChatResponse response) {
        Instant[] capturedNow = new Instant[1];
        String[] capturedOrderSn = new String[1];
        withSessionLock(sessionKey(memberToken, conversationId), () -> {
            ConversationMemory current = load(memberToken, conversationId);
            String orderSn = current == null ? null : current.orderSn();
            ConversationStep step;
            String ticketId = null;
            Long orderItemId = null;
            String reason = null;
            String learned = orderSnFrom(response);
            if (learned != null) {
                orderSn = learned;
            }
            if (response.confirm() != null) {
                step = ConversationStep.AWAIT_CONFIRM;
                ticketId = response.confirm().ticketId();
                orderItemId = response.confirm().orderItemId();
                reason = response.confirm().reason();
                orderSn = response.confirm().orderSn();
            } else if (waitingForOrderSn(response)) {
                step = ConversationStep.NEED_ORDER_SN;
            } else if (shouldPreserveConfirm(memberToken, current, response, learned)) {
                step = ConversationStep.AWAIT_CONFIRM;
                ticketId = current.ticketId();
                orderItemId = current.orderItemId();
                reason = current.reason();
                if (orderSn == null) {
                    orderSn = current.orderSn();
                }
            } else {
                step = ConversationStep.CHAT;
            }
            List<StoredTurn> turns = new ArrayList<>(current == null ? List.of() : current.turns());
            turns.add(new StoredTurn("user", clip(userText)));
            turns.add(new StoredTurn("assistant", clip(response.reply())));
            String priorSummary = current == null ? null : current.summary();
            SessionSummarizer.Compact compact = SessionSummarizer.compact(priorSummary, turns, WINDOW * 2);
            String facts = extractToolFacts(response);
            if (facts == null && current != null) {
                facts = current.facts();
            }
            Instant now = Instant.now();
            List<String> recentOrderSns = mergeRecentOrders(
                    current == null ? List.of() : current.recentOrderSns(),
                    extractAllOrderSns(response),
                    orderSn);
            ConversationMemory memory = new ConversationMemory(
                    conversationId, Tokens.identityHash(memberToken), step, orderSn, ticketId, orderItemId, reason,
                    compact.summary(), compact.turns(), now, facts, recentOrderSns);
            store.save(sessionKey(memberToken, conversationId), write(memory), sessionIdle());
            capturedNow[0] = now;
            capturedOrderSn[0] = orderSn;
        });
        persistTranscript(memberToken, conversationId, userText, response, capturedOrderSn[0], capturedNow[0]);
    }

    public void recordAudit(String memberToken, String ticketId, ConfirmTicket ticket, boolean success,
                            int code, String returnId, String message) {
        ActionLog existing = findAudit(ticketId);
        if (existing != null && existing.success() && !success) {
            return;
        }
        Instant now = Instant.now();
        ActionLog log = new ActionLog(
                ticketId,
                Tokens.identityHash(memberToken),
                ticket == null ? "APPLY_RETURN" : ticket.action(),
                ticket == null ? (existing == null ? null : existing.orderSn()) : ticket.orderSn(),
                ticket == null ? (existing == null ? null : existing.orderItemId()) : ticket.orderItemId(),
                ticket == null ? (existing == null ? null : existing.conversationId()) : ticket.conversationId(),
                success,
                code,
                returnId,
                message,
                now);
        store.save(AUDIT_PREFIX + ticketId, write(log), AUDIT_TTL);
        if (auditRepository != null) {
            auditRepository.upsert(
                    log.ticketId(), log.member(), log.action(), log.orderSn(), log.orderItemId(),
                    log.conversationId(), log.success(), log.code(), log.returnId(), log.message(), now);
        }
    }

    public ActionLog findAudit(String ticketId) {
        String json = store.get(AUDIT_PREFIX + ticketId);
        if (json == null) {
            return null;
        }
        return read(json, ActionLog.class);
    }

    public void clearPending(String memberToken, String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        withSessionLock(sessionKey(memberToken, conversationId), () -> {
            ConversationMemory memory = load(memberToken, conversationId);
            if (memory == null || memory.step() != ConversationStep.AWAIT_CONFIRM) {
                return;
            }
            store.save(sessionKey(memberToken, conversationId), write(memory.clearedPending()), sessionIdle());
        });
    }

    /**
     * 入口带单：覆盖当前会话订单号，并清掉未确认票（换单不应沿用旧确认卡）。
     */
    public void bindOrderSn(String memberToken, String conversationId, String orderSn) {
        if (conversationId == null || conversationId.isBlank() || orderSn == null || orderSn.isBlank()) {
            return;
        }
        withSessionLock(sessionKey(memberToken, conversationId), () -> {
            ConversationMemory current = load(memberToken, conversationId);
            ConversationMemory memory = new ConversationMemory(
                    conversationId,
                    Tokens.identityHash(memberToken),
                    ConversationStep.CHAT,
                    orderSn.trim(),
                    null,
                    null,
                    null,
                    current == null ? null : current.summary(),
                    current == null ? List.of() : current.turns(),
                    Instant.now(),
                    null,
                    List.of(orderSn.trim()));
            store.save(sessionKey(memberToken, conversationId), write(memory), sessionIdle());
        });
    }

    private void persistTranscript(String memberToken, String conversationId, String userText,
                                   ChatResponse response, String orderSn, Instant at) {
        if (transcriptRepository == null) {
            return;
        }
        try {
            String hash = Tokens.identityHash(memberToken);
            String tools = toolNames(response);
            transcriptRepository.append(conversationId, hash, "user", userText, response.intent(), orderSn, null, at);
            transcriptRepository.append(conversationId, hash, "assistant",
                    response.reply() == null ? "" : response.reply(),
                    response.intent(), orderSn, tools, at);
        } catch (RuntimeException exception) {
            log.warn("chat transcript persist failed conversationId={}: {}",
                    conversationId, exception.getMessage());
        }
    }

    private static String toolNames(ChatResponse response) {
        if (response.debug() == null) {
            return null;
        }
        Object calls = response.debug().get("toolCalls");
        if (!(calls instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map && map.get("name") != null) {
                if (!builder.isEmpty()) {
                    builder.append(',');
                }
                builder.append(map.get("name"));
            }
        }
        return builder.isEmpty() ? null : builder.toString();
    }

    private Duration sessionIdle() {
        if (properties == null || properties.agent() == null || properties.agent().support() == null) {
            return Duration.ofHours(24);
        }
        return properties.agent().support().sessionIdle();
    }

    private static String sessionKey(String memberToken, String conversationId) {
        return SESSION_PREFIX + Tokens.identityHash(memberToken) + ":" + conversationId;
    }

    private void withSessionLock(String sessionKey, Runnable action) {
        Object stripe = stripes[(sessionKey.hashCode() & 0x7fffffff) % STRIPE_COUNT];
        synchronized (stripe) {
            String lockKey = LOCK_PREFIX + sessionKey;
            String lockToken = null;
            long deadline = System.currentTimeMillis() + LOCK_WAIT_MS;
            while (true) {
                try {
                    lockToken = store.tryLock(lockKey, LOCK_TTL);
                } catch (RuntimeException exception) {
                    log.warn("session lock acquire failed, proceeding under local monitor: {}", exception.getMessage());
                    break;
                }
                if (lockToken != null || System.currentTimeMillis() >= deadline) {
                    break;
                }
                try {
                    Thread.sleep(15L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                action.run();
            } finally {
                if (lockToken != null) {
                    try {
                        store.unlock(lockKey, lockToken);
                    } catch (RuntimeException ignored) {
                        // 锁带短 TTL，释放失败自动过期
                    }
                }
            }
        }
    }

    private static Object[] initStripes() {
        Object[] array = new Object[STRIPE_COUNT];
        for (int i = 0; i < STRIPE_COUNT; i++) {
            array[i] = new Object();
        }
        return array;
    }

    private static String orderSnFrom(ChatResponse response) {
        if (response.confirm() != null && response.confirm().orderSn() != null && !response.confirm().orderSn().isBlank()) {
            return response.confirm().orderSn();
        }
        if (response.debug() == null) {
            return null;
        }
        Object calls = response.debug().get("toolCalls");
        if (!(calls instanceof List<?> list)) {
            return null;
        }
        String found = null;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            Object arguments = map.get("arguments");
            if (!(arguments instanceof Map<?, ?> args)) {
                continue;
            }
            Object orderSn = args.get("orderSn");
            if (orderSn != null && !orderSn.toString().isBlank()) {
                found = orderSn.toString();
            }
        }
        return found;
    }

    private static boolean waitingForOrderSn(ChatResponse response) {
        if (response.intent() == null) {
            return false;
        }
        boolean afterSaleOrAddress = IntentType.AFTER_SALE.name().equals(response.intent())
                || IntentType.CHANGE_ADDRESS.name().equals(response.intent());
        if (!afterSaleOrAddress) {
            return false;
        }
        if (response.reply() != null && (response.reply().contains("请提供订单号")
                || (noToolCalls(response) && (response.reply().contains("订单号") || response.reply().contains("单号"))))) {
            return true;
        }
        if (response.debug() == null) {
            return false;
        }
        Object calls = response.debug().get("toolCalls");
        if (!(calls instanceof List<?> list)) {
            return false;
        }
        for (Object item : list) {
            if (item instanceof Map<?, ?> map && "PARAM".equals(map.get("errorKind"))) {
                Object message = map.get("message");
                if (message != null && message.toString().contains("请提供订单号")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean noToolCalls(ChatResponse response) {
        if (response.debug() == null) {
            return true;
        }
        Object calls = response.debug().get("toolCalls");
        return !(calls instanceof List<?> list) || list.isEmpty();
    }

    private boolean shouldPreserveConfirm(String memberToken, ConversationMemory current,
                                            ChatResponse response, String learnedOrderSn) {
        if (current == null || current.step() != ConversationStep.AWAIT_CONFIRM || current.ticketId() == null) {
            return false;
        }
        if (learnedOrderSn != null && current.orderSn() != null && !learnedOrderSn.equals(current.orderSn())) {
            return false;
        }
        String intent = response == null ? null : response.intent();
        boolean readSideIntent = IntentType.POLICY.name().equals(intent)
                || IntentType.PRODUCT_QUERY.name().equals(intent)
                || IntentType.ORDER_QUERY.name().equals(intent)
                || IntentType.ORDER_LIST.name().equals(intent)
                || IntentType.RETURN_LIST.name().equals(intent)
                || IntentType.CHITCHAT.name().equals(intent);
        if (!readSideIntent) {
            return false;
        }
        try {
            confirmService.require(memberToken, current.ticketId());
            return true;
        } catch (ApiException exception) {
            return false;
        }
    }

    private static String extractToolFacts(ChatResponse response) {
        if (response == null || response.debug() == null) {
            return null;
        }
        Object raw = response.debug().get("toolFacts");
        if (!(raw instanceof String text) || text.isBlank()) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.length() <= 600 ? trimmed : trimmed.substring(0, 600);
    }

    private static List<String> extractAllOrderSns(ChatResponse response) {
        if (response == null) {
            return List.of();
        }
        Set<String> found = new LinkedHashSet<>();
        if (response.confirm() != null && response.confirm().orderSn() != null
                && !response.confirm().orderSn().isBlank()) {
            found.add(response.confirm().orderSn().trim());
        }
        if (response.debug() != null && response.debug().get("toolCalls") instanceof List<?> calls) {
            for (Object item : calls) {
                if (item instanceof Map<?, ?> map && map.get("arguments") instanceof Map<?, ?> args) {
                    Object sn = args.get("orderSn");
                    if (sn != null && !sn.toString().isBlank()) {
                        found.add(sn.toString().trim());
                    }
                }
            }
        }
        found.addAll(SlotFiller.extractAllOrderSns(response.reply()));
        if (response.debug() != null && response.debug().get("toolFacts") instanceof String factsText) {
            found.addAll(SlotFiller.extractAllOrderSns(factsText));
        }
        return List.copyOf(found);
    }

    private static List<String> mergeRecentOrders(List<String> existing, List<String> newlySeen, String activeOrderSn) {
        Set<String> merged = new LinkedHashSet<>();
        if (existing != null) {
            for (String sn : existing) {
                if (sn != null && !sn.isBlank()) {
                    merged.add(sn.trim());
                }
            }
        }
        if (newlySeen != null) {
            for (String sn : newlySeen) {
                if (sn != null && !sn.isBlank()) {
                    merged.remove(sn.trim());
                    merged.add(sn.trim());
                }
            }
        }
        if (activeOrderSn != null && !activeOrderSn.isBlank()) {
            String active = activeOrderSn.trim();
            merged.remove(active);
            merged.add(active);
        }
        if (merged.isEmpty()) {
            return List.of();
        }
        List<String> list = new ArrayList<>(merged);
        if (list.size() > 5) {
            list = list.subList(list.size() - 5, list.size());
        }
        return List.copyOf(list);
    }

    private static String clip(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() <= TEXT_LIMIT ? trimmed : trimmed.substring(0, TEXT_LIMIT);
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
