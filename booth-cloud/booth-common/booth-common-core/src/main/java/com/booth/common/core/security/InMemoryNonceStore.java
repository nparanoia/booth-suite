package com.booth.common.core.security;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 内存级 Nonce 防重放存储（供单测及未配置 Redis 的轻量场景兜底；生产多实例优先使用 RedisNonceStore）。
 */
public final class InMemoryNonceStore implements NonceStore {

    private static final int PRUNE_THRESHOLD = 10_000;
    private static final int MAX_ENTRIES = 100_000;

    private final ConcurrentHashMap<String, Long> entries = new ConcurrentHashMap<>();
    private final Clock clock;

    public InMemoryNonceStore() {
        this(Clock.systemUTC());
    }

    public InMemoryNonceStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public boolean markIfAbsent(String key, Duration ttl) {
        if (key == null || key.isBlank() || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return false;
        }
        long now = clock.millis();
        long expireAt = now + Math.max(1000L, ttl.toMillis());
        if (entries.size() > PRUNE_THRESHOLD) {
            pruneExpired(now);
        }
        if (entries.size() >= MAX_ENTRIES) {
            pruneExpired(now);
            if (entries.size() >= MAX_ENTRIES) {
                return false;
            }
        }
        AtomicBoolean inserted = new AtomicBoolean(false);
        entries.compute(key, (k, existing) -> {
            if (existing != null && existing > now) {
                return existing;
            }
            inserted.set(true);
            return expireAt;
        });
        return inserted.get();
    }

    private void pruneExpired(long now) {
        entries.entrySet().removeIf(entry -> entry.getValue() <= now);
    }
}
