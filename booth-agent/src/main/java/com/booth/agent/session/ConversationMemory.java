package com.booth.agent.session;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ConversationMemory(
        String conversationId,
        String memberHash,
        ConversationStep step,
        String orderSn,
        String ticketId,
        Long orderItemId,
        String reason,
        String summary,
        List<StoredTurn> turns,
        Instant touchedAt,
        String facts,
        List<String> recentOrderSns
) {
    private static final int MAX_RECENT_ORDERS = 5;

    public ConversationMemory(
            String conversationId,
            String memberHash,
            ConversationStep step,
            String orderSn,
            String ticketId,
            Long orderItemId,
            String reason,
            String summary,
            List<StoredTurn> turns,
            Instant touchedAt
    ) {
        this(conversationId, memberHash, step, orderSn, ticketId, orderItemId, reason, summary, turns, touchedAt, null,
                orderSn == null || orderSn.isBlank() ? List.of() : List.of(orderSn));
    }

    public ConversationMemory(
            String conversationId,
            String memberHash,
            ConversationStep step,
            String orderSn,
            String ticketId,
            Long orderItemId,
            String reason,
            String summary,
            List<StoredTurn> turns,
            Instant touchedAt,
            String facts
    ) {
        this(conversationId, memberHash, step, orderSn, ticketId, orderItemId, reason, summary, turns, touchedAt, facts,
                orderSn == null || orderSn.isBlank() ? List.of() : List.of(orderSn));
    }

    public ConversationMemory {
        turns = turns == null ? List.of() : List.copyOf(turns);
        recentOrderSns = normalizeOrders(recentOrderSns, orderSn);
        if (step == null) {
            step = ConversationStep.CHAT;
        }
        if (summary != null && summary.isBlank()) {
            summary = null;
        }
        if (facts != null && facts.isBlank()) {
            facts = null;
        }
        if (touchedAt == null) {
            touchedAt = Instant.now();
        }
    }

    private static List<String> normalizeOrders(List<String> raw, String fallbackOrderSn) {
        Set<String> ordered = new LinkedHashSet<>();
        if (raw != null) {
            for (String sn : raw) {
                if (sn != null && !sn.isBlank()) {
                    ordered.add(sn.trim());
                }
            }
        }
        if (ordered.isEmpty() && fallbackOrderSn != null && !fallbackOrderSn.isBlank()) {
            ordered.add(fallbackOrderSn.trim());
        }
        if (ordered.isEmpty()) {
            return List.of();
        }
        List<String> list = new ArrayList<>(ordered);
        if (list.size() > MAX_RECENT_ORDERS) {
            list = list.subList(list.size() - MAX_RECENT_ORDERS, list.size());
        }
        return List.copyOf(list);
    }

    public ConversationMemory clearedPending() {
        return new ConversationMemory(conversationId, memberHash, ConversationStep.CHAT,
                orderSn, null, null, null, summary, turns, Instant.now(), facts, recentOrderSns);
    }

    /** 空闲超时后：保留订单绑定，清空原文、事实摘要与确认态。 */
    public ConversationMemory resetAfterIdle() {
        return new ConversationMemory(conversationId, memberHash, ConversationStep.CHAT,
                orderSn, null, null, null, null, List.of(), Instant.now(), null,
                orderSn == null || orderSn.isBlank() ? List.of() : List.of(orderSn));
    }
}
