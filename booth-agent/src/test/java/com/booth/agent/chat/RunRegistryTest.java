package com.booth.agent.chat;

import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RunRegistryTest {

    @Test
    void localCancelChecksOwnerAndCancelsRun() {
        RunRegistry registry = new RunRegistry();
        ChatRun run = registry.start("member-a", "conv-1");

        ApiException denied = assertThrows(ApiException.class, () -> registry.cancel("member-b", run.id()));
        assertEquals(40301, denied.getCode());
        assertFalse(run.cancelled());

        assertTrue(registry.cancel("member-a", run.id()));
        assertTrue(run.cancelled());

        registry.finish(run.id());
        assertFalse(registry.cancel("member-a", run.id()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void remoteCancelVerifiesRedisOwnerPublishesBroadcastAndStopsOriginInstance() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);

        RunRegistry nodeA = new RunRegistry(redis);
        RunRegistry nodeB = new RunRegistry(redis);

        ChatRun run = nodeA.start("member-a", "conv-remote");
        String ownerKey = "booth:agent:run:owner:" + run.id();
        String expectedHash = Tokens.fingerprint("member-a");
        verify(values).set(eq(ownerKey), eq(expectedHash), any(Duration.class));

        when(values.get(ownerKey)).thenReturn(expectedHash);

        ApiException denied = assertThrows(ApiException.class, () -> nodeB.cancel("member-b", run.id()));
        assertEquals(40301, denied.getCode());
        assertFalse(run.cancelled());

        assertTrue(nodeB.cancel("member-a", run.id()));
        verify(redis).convertAndSend(RunRegistry.CANCEL_CHANNEL, run.id());
        verify(redis).delete(ownerKey);

        nodeA.onRemoteCancel(run.id());
        assertTrue(run.cancelled());
    }

    @Test
    void redisFailureDegradesGracefullyWithoutBreakingLocalRun() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new RuntimeException("redis down"));
        when(redis.delete(anyString())).thenThrow(new RuntimeException("redis down"));

        RunRegistry registry = new RunRegistry(redis);
        ChatRun run = registry.start("member-a", "conv-degrade");
        assertTrue(registry.cancel("member-a", run.id()));
        assertTrue(run.cancelled());
        registry.finish(run.id());
    }
}
