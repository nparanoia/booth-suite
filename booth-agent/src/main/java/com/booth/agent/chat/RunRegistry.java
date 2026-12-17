package com.booth.agent.chat;

import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 活跃 SSE 会话注册表：本机保存 {@link ChatRun}，跨实例通过 Redis 归属键 + Pub/Sub 广播取消。
 */
@Slf4j
@Component
public class RunRegistry {

    public static final String CANCEL_CHANNEL = "booth:agent:run:cancel";
    private static final String OWNER_KEY_PREFIX = "booth:agent:run:owner:";
    private static final Duration OWNER_TTL = Duration.ofMinutes(3);

    private final ConcurrentHashMap<String, ChatRun> runs = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;

    public RunRegistry() {
        this((StringRedisTemplate) null);
    }

    @Autowired
    public RunRegistry(ObjectProvider<StringRedisTemplate> redisProvider) {
        this(redisProvider == null ? null : redisProvider.getIfAvailable());
    }

    RunRegistry(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public ChatRun start(String memberToken, String conversationId) {
        ChatRun run = ChatRun.start(memberToken, conversationId);
        runs.put(run.id(), run);
        if (redis != null) {
            try {
                redis.opsForValue().set(OWNER_KEY_PREFIX + run.id(), run.memberHash(), OWNER_TTL);
            } catch (RuntimeException exception) {
                log.warn("写入 SSE 运行归属键失败，降级本机注册，runId={}", run.id(), exception);
            }
        }
        return run;
    }

    public boolean cancel(String memberToken, String runId) {
        if (runId == null || runId.isBlank()) {
            return false;
        }
        String memberHash = Tokens.identityHash(memberToken);
        ChatRun local = runs.get(runId);
        if (local != null) {
            if (!local.memberHash().equals(memberHash)) {
                throw new ApiException(403, 40301, "不能取消别人的对话");
            }
            boolean cancelled = local.cancel();
            deleteOwnerQuietly(runId);
            return cancelled;
        }
        if (redis == null) {
            return false;
        }
        String ownerHash;
        try {
            ownerHash = redis.opsForValue().get(OWNER_KEY_PREFIX + runId);
        } catch (RuntimeException exception) {
            log.warn("查询跨实例 SSE 运行归属失败，runId={}", runId, exception);
            return false;
        }
        if (ownerHash == null) {
            return false;
        }
        if (!ownerHash.equals(memberHash)) {
            throw new ApiException(403, 40301, "不能取消别人的对话");
        }
        try {
            redis.convertAndSend(CANCEL_CHANNEL, runId);
            redis.delete(OWNER_KEY_PREFIX + runId);
            return true;
        } catch (RuntimeException exception) {
            log.warn("广播跨实例 SSE 取消失败，runId={}", runId, exception);
            return false;
        }
    }

    /** 收到其他实例通过 Redis Pub/Sub 发来的取消广播后，停止本机对应流。 */
    public void onRemoteCancel(String runId) {
        if (runId == null || runId.isBlank()) {
            return;
        }
        ChatRun run = runs.get(runId.trim());
        if (run != null) {
            run.cancel();
        }
    }

    public void finish(String runId) {
        if (runId != null) {
            runs.remove(runId);
            deleteOwnerQuietly(runId);
        }
    }

    private void deleteOwnerQuietly(String runId) {
        if (redis == null) {
            return;
        }
        try {
            redis.delete(OWNER_KEY_PREFIX + runId);
        } catch (RuntimeException ignored) {
            // 归属键自带短 TTL，删除失败仅日志降级即可
        }
    }
}
