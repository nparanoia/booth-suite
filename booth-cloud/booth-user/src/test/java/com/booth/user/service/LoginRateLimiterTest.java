package com.booth.user.service;

import com.booth.common.core.exception.BizException;
import com.booth.user.error.UserErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LoginRateLimiterTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private LoginRateLimiter limiter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        limiter = new LoginRateLimiter(redis);
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordFailUsesAtomicLuaScriptForAccountAndIp() {
        limiter.recordFail("member", "10.0.0.1", "Alice");

        verify(redis).execute(any(RedisScript.class), eq(List.of("booth:login:fail:member:acct:alice")), eq("900"));
        verify(redis).execute(any(RedisScript.class), eq(List.of("booth:login:fail:member:ip:10.0.0.1")), eq("900"));
        verify(values, never()).increment(any());
    }

    @Test
    void guardBlocksLockedAccountWithoutBlockingOtherUsersOnSameIp() {
        when(values.get("booth:login:fail:member:acct:alice")).thenReturn("10");
        when(values.get("booth:login:fail:member:acct:bob")).thenReturn("0");
        when(values.get("booth:login:fail:member:ip:10.0.0.1")).thenReturn("10");

        BizException blocked = assertThrows(BizException.class, () -> limiter.guard("member", "10.0.0.1", "Alice"));
        assertEquals(UserErrorCode.LOGIN_RATE_LIMITED, blocked.getErrorCode());

        limiter.guard("member", "10.0.0.1", "Bob");
    }

    @Test
    void guardBlocksIpAtHighWatermarkAndClearOnlyDeletesAccountKey() {
        when(values.get("booth:login:fail:member:acct:bob")).thenReturn("1");
        when(values.get("booth:login:fail:member:ip:10.0.0.1")).thenReturn("30");

        BizException blocked = assertThrows(BizException.class, () -> limiter.guard("member", "10.0.0.1", "Bob"));
        assertEquals(UserErrorCode.LOGIN_RATE_LIMITED, blocked.getErrorCode());

        limiter.clear("member", "10.0.0.1", "Bob");
        verify(redis).delete("booth:login:fail:member:acct:bob");
        verify(redis, never()).delete("booth:login:fail:member:ip:10.0.0.1");
    }
}
