package com.booth.agent.write;

import java.time.Instant;

public record WriteActionRecord(
        long id,
        String ticketId,
        String memberHash,
        String action,
        String paramFingerprint,
        String orderSn,
        Long orderItemId,
        String conversationId,
        String payloadJson,
        WriteActionStatus status,
        int attempts,
        int maxAttempts,
        String lastError,
        String resultRef,
        Instant createdAt,
        Instant updatedAt,
        String resolvedBy
) {
    public WriteActionRecord(
            long id,
            String ticketId,
            String memberHash,
            String action,
            String paramFingerprint,
            String orderSn,
            Long orderItemId,
            String conversationId,
            String payloadJson,
            WriteActionStatus status,
            int attempts,
            int maxAttempts,
            String lastError,
            String resultRef,
            Instant createdAt,
            Instant updatedAt) {
        this(id, ticketId, memberHash, action, paramFingerprint, orderSn, orderItemId,
                conversationId, payloadJson, status, attempts, maxAttempts, lastError, resultRef,
                createdAt, updatedAt, null);
    }
}
