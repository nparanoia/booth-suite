package com.booth.common.redis;

import com.booth.common.core.security.NonceStore;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * 基于 Redis SET NX EX 的分布式防重放存储。
 */
@RequiredArgsConstructor
public class RedisNonceStore implements NonceStore {

    private static final String PREFIX = "booth:nonce:";

    private final StringRedisTemplate redis;

    @Override
    public boolean markIfAbsent(String key, Duration ttl) {
        if (key == null || key.isBlank() || ttl == null || ttl.isZero() || ttl.isNegative()) {
            return false;
        }
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(PREFIX + key, "1", ttl));
    }
}
