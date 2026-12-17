package com.booth.agent.ops;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.booth.agent.support.InMemoryConfirmStore;
import com.booth.agent.trace.TurnTrace;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OpsMetricsTest {

    @Test
    void countsPolicyAndWrites() {
        OpsMetrics metrics = new OpsMetrics(new InMemoryConfirmStore(), new ObjectMapper());
        metrics.observe(new TurnTrace("c1", "h", "POLICY", true, List.of("search_policy"),
                "q", 1, null, Instant.now()));
        metrics.observe(new TurnTrace("c1", "h", "POLICY", false, List.of("search_policy"),
                "q", 1, null, Instant.now()));
        metrics.observe(new TurnTrace("c1", "h", "AFTER_SALE", false, List.of("apply_return"),
                "o", 1, null, Instant.now()));
        metrics.observe(new TurnTrace("c1", "h", "CANCEL_ORDER", false, List.of("cancel_order"),
                "o", 1, "400", Instant.now()));
        metrics.observe(new TurnTrace("c1", "h", "CHANGE_ADDRESS", false, List.of("change_address"),
                "o", 1, null, Instant.now()));
        metrics.observe(new TurnTrace("c1", "h", "CHANGE_ADDRESS", false, List.of("change_address"),
                "o", 1, "400", Instant.now()));

        Map<String, Object> summary = metrics.summary();
        assertEquals(2, summary.get("chats"));
        assertEquals(1, summary.get("policyHits"));
        assertEquals(1, summary.get("policyMisses"));
        assertEquals(1, summary.get("writeReturns"));
        assertEquals(0, summary.get("writeCancels"));
        assertEquals(1, summary.get("writeAddressChanges"));
        assertEquals(2, summary.get("writeFails"));
        assertEquals(0, summary.get("toolErrors"));
        assertEquals(2, ((Map<?, ?>) summary.get("tools")).get("search_policy"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void usesRedisAtomicHincrbyWhenRedisPresent() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(redis.opsForHash()).thenReturn(hashOps);

        OpsMetrics metrics = new OpsMetrics(new InMemoryConfirmStore(), new ObjectMapper(), redis);
        metrics.observe(new TurnTrace("c1", "h", "POLICY", true, List.of("search_policy"),
                "q", 1, null, Instant.now()));
        metrics.observe(new TurnTrace("c1", "h", "CHANGE_ADDRESS", false, List.of("change_address"),
                "o", 1, null, Instant.now()));
        metrics.observe(new TurnTrace("c1", "h", "CHANGE_ADDRESS", false, List.of("change_address"),
                "o", 1, "502", Instant.now()));

        verify(hashOps).increment(anyString(), eq("chats"), eq(1L));
        verify(hashOps).increment(anyString(), eq("policyHits"), eq(1L));
        verify(hashOps).increment(anyString(), eq("tool:search_policy"), eq(1L));
        verify(hashOps).increment(anyString(), eq("writeAddressChanges"), eq(1L));
        verify(hashOps).increment(anyString(), eq("writeFails"), eq(1L));
        verify(redis, org.mockito.Mockito.times(3)).expire(anyString(), any(Duration.class));

        when(hashOps.entries(anyString())).thenReturn(Map.of(
                "chats", "2",
                "writeAddressChanges", "3",
                "writeFails", "1"));
        OpsMetrics.DayBucket bucket = metrics.today();
        assertEquals(2, bucket.chats);
        assertEquals(3, bucket.writeAddressChanges);
        assertEquals(1, bucket.writeFails);
    }

    @Test
    void recordsMicrometerCountersAndLatencyTimers() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        OpsMetrics metrics = new OpsMetrics(new InMemoryConfirmStore(), new ObjectMapper(), null, registry);

        metrics.observe(new TurnTrace("c1", "h", "POLICY", true, List.of("search_policy"),
                "q", 45, null, Instant.now()));
        metrics.observe(new TurnTrace("c2", "h", "POLICY", false, List.of("search_policy"),
                "q", 30, "TIMEOUT", Instant.now()));
        metrics.observe(new TurnTrace("c3", "h", "AFTER_SALE", false, List.of("apply_return"),
                "o", 120, null, Instant.now()));

        assertEquals(2.0, registry.counter("booth.agent.chat.requests", "intent", "POLICY").count());
        assertEquals(1.0, registry.counter("booth.agent.policy.retrieval", "outcome", "hit").count());
        assertEquals(1.0, registry.counter("booth.agent.policy.retrieval", "outcome", "miss").count());
        assertEquals(1.0, registry.counter("booth.agent.tool.errors", "error", "TIMEOUT").count());
        assertEquals(1.0, registry.counter("booth.agent.write.executions",
                "action", "apply_return", "outcome", "success").count());
        assertTrue(registry.timer("booth.agent.chat.latency", "intent", "POLICY").count() == 2);
    }
}
