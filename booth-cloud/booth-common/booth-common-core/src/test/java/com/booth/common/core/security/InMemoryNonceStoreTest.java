package com.booth.common.core.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InMemoryNonceStoreTest {

    @Test
    void blocksReplayWithinTtlAndAllowsAfterExpiry() {
        AtomicLong nowMs = new AtomicLong(1_700_000_000_000L);
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(nowMs.get());
            }
        };

        InMemoryNonceStore store = new InMemoryNonceStore(clock);
        assertTrue(store.markIfAbsent("inner:n1", Duration.ofSeconds(10)));
        assertFalse(store.markIfAbsent("inner:n1", Duration.ofSeconds(10)));

        nowMs.addAndGet(11_000L);
        assertTrue(store.markIfAbsent("inner:n1", Duration.ofSeconds(10)));
    }
}
