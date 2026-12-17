package com.booth.user.service;

import com.booth.common.core.exception.BizException;
import com.booth.user.error.UserErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.List;

/**
 * 登录失败按「账号 + IP」双维度原子限流：默认同一账号失败 10 次锁定，同出口 IP 放宽到 30 次，均可通过配置覆盖。
 */
@Service
public class LoginRateLimiter {

    private static final String PREFIX = "booth:login:fail:";
    private static final DefaultRedisScript<Long> RECORD_FAIL_SCRIPT = new DefaultRedisScript<>(
            """
                    local count = redis.call('INCR', KEYS[1])
                    if count == 1 or redis.call('TTL', KEYS[1]) < 0 then
                      redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                    end
                    return count
                    """,
            Long.class);

    private final StringRedisTemplate redis;
    private final int maxAccountFails;
    private final int maxIpFails;
    private final Duration window;

    public LoginRateLimiter(StringRedisTemplate redis) {
        this(redis, 10, 30, Duration.ofMinutes(15));
    }

    @Autowired
    public LoginRateLimiter(StringRedisTemplate redis,
                            @Value("${booth.login.max-account-fails:10}") int maxAccountFails,
                            @Value("${booth.login.max-ip-fails:30}") int maxIpFails,
                            @Value("${booth.login.window:15m}") Duration window) {
        this.redis = redis;
        this.maxAccountFails = Math.max(1, maxAccountFails);
        this.maxIpFails = Math.max(1, maxIpFails);
        this.window = window == null || window.isZero() || window.isNegative() ? Duration.ofMinutes(15) : window;
    }

    public void guard(String scope, String ip) {
        checkThreshold(ipKey(scope, ip), maxIpFails);
    }

    public void guard(String scope, String ip, String account) {
        if (StringUtils.hasText(account)) {
            checkThreshold(accountKey(scope, account), maxAccountFails);
        }
        checkThreshold(ipKey(scope, ip), maxIpFails);
    }

    public void recordFail(String scope, String ip) {
        recordKey(ipKey(scope, ip));
    }

    public void recordFail(String scope, String ip, String account) {
        if (StringUtils.hasText(account)) {
            recordKey(accountKey(scope, account));
        }
        recordKey(ipKey(scope, ip));
    }

    public void clear(String scope, String ip) {
        redis.delete(ipKey(scope, ip));
    }

    public void clear(String scope, String ip, String account) {
        if (StringUtils.hasText(account)) {
            redis.delete(accountKey(scope, account));
        }
    }

    private void checkThreshold(String key, int maxFails) {
        String raw = redis.opsForValue().get(key);
        if (raw == null) {
            return;
        }
        try {
            if (Integer.parseInt(raw) >= maxFails) {
                throw new BizException(UserErrorCode.LOGIN_RATE_LIMITED);
            }
        } catch (NumberFormatException ignored) {
            redis.delete(key);
        }
    }

    private void recordKey(String key) {
        redis.execute(RECORD_FAIL_SCRIPT, List.of(key), String.valueOf(window.toSeconds()));
    }

    private static String ipKey(String scope, String ip) {
        String safeIp = StringUtils.hasText(ip) ? ip.trim() : "unknown";
        return PREFIX + scope + ":ip:" + safeIp;
    }

    private static String accountKey(String scope, String account) {
        return PREFIX + scope + ":acct:" + account.trim().toLowerCase();
    }
}
