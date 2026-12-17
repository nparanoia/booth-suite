package com.booth.agent.governance;

import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 同会员、同会话、同正文在短窗口内的防抖拦截，防止连点重复消费限流与模型配额。
 */
@Slf4j
@Component
public class RequestDedupGuard {

    private static final String PREFIX = "booth:agent:dedup:";
    private static final int MAX_LOCAL_KEYS = 4096;

    private final int dedupSeconds;
    private final ConfirmStore store;
    private final ConcurrentHashMap<String, Long> localSeen = new ConcurrentHashMap<>();

    @Autowired
    public RequestDedupGuard(BoothAgentProperties properties, ObjectProvider<ConfirmStore> storeProvider) {
        this(properties.agent().governance().requestDedupSeconds(),
                storeProvider == null ? null : storeProvider.getIfAvailable());
    }

    public RequestDedupGuard(int dedupSeconds, ConfirmStore store) {
        this.dedupSeconds = dedupSeconds;
        this.store = store;
    }

    public void checkDuplicate(String memberKey, String conversationId, String message) {
        if (dedupSeconds <= 0 || !StringUtils.hasText(message)) {
            return;
        }
        String conv = conversationId == null ? "" : conversationId.trim();
        String key = PREFIX + Tokens.identityHash(memberKey) + ":" + sha256Hex(conv + "\0" + message.trim());
        Duration ttl = Duration.ofSeconds(dedupSeconds);
        boolean claimed;
        if (store != null) {
            try {
                claimed = store.setIfAbsent(key, "1", ttl);
            } catch (RuntimeException exception) {
                log.warn("dedup Redis check failed, falling back to local cache: {}", exception.getMessage());
                claimed = claimLocal(key, ttl.toMillis());
            }
        } else {
            claimed = claimLocal(key, ttl.toMillis());
        }
        if (!claimed) {
            throw new ApiException(429, 42903, "请勿重复提交相同消息，请稍后再试");
        }
    }

    private boolean claimLocal(String key, long ttlMs) {
        long now = System.currentTimeMillis();
        if (localSeen.size() >= MAX_LOCAL_KEYS) {
            localSeen.entrySet().removeIf(entry -> entry.getValue() <= now);
            if (localSeen.size() >= MAX_LOCAL_KEYS) {
                localSeen.clear();
            }
        }
        long expiresAt = now + ttlMs;
        boolean[] inserted = {false};
        localSeen.compute(key, (k, old) -> {
            if (old == null || old <= now) {
                inserted[0] = true;
                return expiresAt;
            }
            return old;
        });
        return inserted[0];
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
