package com.booth.agent.governance;

import com.booth.agent.common.ApiException;
import com.booth.agent.config.BoothAgentProperties;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class UserRateLimiterTest {

    @Test
    void blocksWhenOverPerMinute() {
        InMemoryUserRateLimiter limiter = new InMemoryUserRateLimiter(5, 2);
        limiter.acquire("u1").close();
        limiter.acquire("u1").close();
        ApiException ex = assertThrows(ApiException.class, () -> limiter.acquire("u1"));
        assertEquals(42901, ex.getCode());
    }

    @Test
    void blocksConcurrent() {
        InMemoryUserRateLimiter limiter = new InMemoryUserRateLimiter(1, 20);
        UserRateLimiter.Lease first = limiter.acquire("u2");
        ApiException ex = assertThrows(ApiException.class, () -> limiter.acquire("u2"));
        assertEquals(42902, ex.getCode());
        first.close();
        limiter.acquire("u2").close();
    }

    @Test
    void inMemoryLeaseCloseIsIdempotentAndNeverGoesNegative() {
        InMemoryUserRateLimiter limiter = new InMemoryUserRateLimiter(1, 20);
        UserRateLimiter.Lease lease = limiter.acquire("u3");
        lease.close();
        lease.close();
        lease.close();

        UserRateLimiter.Lease next = limiter.acquire("u3");
        ApiException ex = assertThrows(ApiException.class, () -> limiter.acquire("u3"));
        assertEquals(42902, ex.getCode());
        next.close();
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisLeaseCloseIsIdempotentAndUsesLuaFloorScript() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(1L);
        when(redis.execute(any(RedisScript.class), anyList())).thenReturn(0L);

        BoothAgentProperties props = new BoothAgentProperties(
                "http://localhost:8080",
                new BoothAgentProperties.Agent(
                        Duration.ofMinutes(10), 1, 0.72, 4, 1,
                        new BoothAgentProperties.Agent.Llm(false, "", "", ""),
                        null,
                        new BoothAgentProperties.Agent.Governance(2, 30, Duration.ofSeconds(8), 2, false),
                        null, null));

        RedisUserRateLimiter limiter = new RedisUserRateLimiter(redis, props);
        UserRateLimiter.Lease lease = limiter.acquire("u4");
        lease.close();
        lease.close();
        lease.close();

        verify(redis, times(1)).execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString(), anyString());
        verify(redis, times(1)).execute(any(RedisScript.class), anyList());
        verify(redis, never()).opsForValue();
    }
}
