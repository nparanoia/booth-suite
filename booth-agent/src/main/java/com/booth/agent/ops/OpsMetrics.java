package com.booth.agent.ops;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.booth.agent.confirm.ConfirmStore;
import com.booth.agent.trace.TurnTrace;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 按自然日汇总轨迹计数，供运营面板；同步导出 Micrometer/Prometheus 业务指标。
 * 运行时优先用 Redis Hash + HINCRBY 原子计数，单测回落 ConfirmStore。
 */
@Service
public class OpsMetrics {

    private static final String KEY_PREFIX = "booth:agent:ops:";
    private static final String HASH_PREFIX = "booth:agent:ops:h:";
    private static final String TOOL_FIELD_PREFIX = "tool:";
    private static final Duration TTL = Duration.ofDays(14);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ConfirmStore store;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redis;
    private final MeterRegistry meterRegistry;

    public OpsMetrics(ConfirmStore store, ObjectMapper objectMapper) {
        this(store, objectMapper, (StringRedisTemplate) null, (MeterRegistry) null);
    }

    @Autowired
    public OpsMetrics(ConfirmStore store, ObjectMapper objectMapper,
                      ObjectProvider<StringRedisTemplate> redisProvider,
                      ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(store, objectMapper,
                redisProvider == null ? null : redisProvider.getIfAvailable(),
                meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable());
    }

    OpsMetrics(ConfirmStore store, ObjectMapper objectMapper, StringRedisTemplate redis) {
        this(store, objectMapper, redis, null);
    }

    public OpsMetrics(ConfirmStore store, ObjectMapper objectMapper,
                      StringRedisTemplate redis, MeterRegistry meterRegistry) {
        this.store = store;
        this.objectMapper = objectMapper;
        this.redis = redis;
        this.meterRegistry = meterRegistry;
    }

    public void observe(TurnTrace trace) {
        if (trace == null) {
            return;
        }
        recordMicrometer(trace);
        String day = LocalDate.now(ZONE).toString();
        if (redis != null) {
            observeRedis(day, trace);
            return;
        }
        synchronized (this) {
            DayBucket bucket = load(day);
            applyTrace(bucket, trace);
            save(day, bucket);
        }
    }

    private void recordMicrometer(TurnTrace trace) {
        if (meterRegistry == null) {
            return;
        }
        boolean syntheticWrite = isSyntheticWriteTrace(trace);
        if (!syntheticWrite) {
            String intent = trace.intent() == null || trace.intent().isBlank() ? "UNKNOWN" : trace.intent();
            Counter.builder("booth.agent.chat.requests")
                    .description("智能客服对话请求数")
                    .tag("intent", intent)
                    .register(meterRegistry)
                    .increment();
            Timer.builder("booth.agent.chat.latency")
                    .description("智能客服单轮对话耗时")
                    .tag("intent", intent)
                    .publishPercentileHistogram()
                    .register(meterRegistry)
                    .record(Math.max(0L, trace.elapsedMs()), TimeUnit.MILLISECONDS);
            if ("POLICY".equals(intent)) {
                Counter.builder("booth.agent.policy.retrieval")
                        .description("政策 RAG 检索命中情况")
                        .tag("outcome", trace.retrievalHit() ? "hit" : "miss")
                        .register(meterRegistry)
                        .increment();
            }
            if (trace.errorCode() != null && !trace.errorCode().isBlank()) {
                Counter.builder("booth.agent.tool.errors")
                        .description("智能客服工具调用异常数")
                        .tag("error", trace.errorCode())
                        .register(meterRegistry)
                        .increment();
            }
        } else if (trace.tools() != null) {
            String outcome = trace.errorCode() == null ? "success" : "fail";
            for (String tool : trace.tools()) {
                if (tool == null || tool.isBlank()) {
                    continue;
                }
                Counter.builder("booth.agent.write.executions")
                        .description("智能客服确认写操作执行数")
                        .tag("action", tool)
                        .tag("outcome", outcome)
                        .register(meterRegistry)
                        .increment();
            }
        }
    }

    private void observeRedis(String day, TurnTrace trace) {
        String key = HASH_PREFIX + day;
        HashOperations<String, Object, Object> ops = redis.opsForHash();
        boolean syntheticWrite = isSyntheticWriteTrace(trace);
        if (!syntheticWrite) {
            ops.increment(key, "chats", 1L);
        }
        if ("POLICY".equals(trace.intent())) {
            ops.increment(key, trace.retrievalHit() ? "policyHits" : "policyMisses", 1L);
        }
        if (trace.tools() != null) {
            for (String tool : trace.tools()) {
                if (tool == null || tool.isBlank()) {
                    continue;
                }
                ops.increment(key, TOOL_FIELD_PREFIX + tool, 1L);
                if (isReturnTool(tool)) {
                    ops.increment(key, trace.errorCode() == null ? "writeReturns" : "writeFails", 1L);
                }
                if (isCancelTool(tool)) {
                    ops.increment(key, trace.errorCode() == null ? "writeCancels" : "writeFails", 1L);
                }
                if (isChangeAddressTool(tool)) {
                    ops.increment(key, trace.errorCode() == null ? "writeAddressChanges" : "writeFails", 1L);
                }
            }
        }
        if (trace.errorCode() != null && !syntheticWrite) {
            ops.increment(key, "toolErrors", 1L);
        }
        redis.expire(key, TTL);
    }

    private static void applyTrace(DayBucket bucket, TurnTrace trace) {
        // recordConfirm 的合成轨迹用 apply_return/cancel_order；对话内工具名是 prepare_*，仍计 chats
        boolean syntheticWrite = isSyntheticWriteTrace(trace);
        if (!syntheticWrite) {
            bucket.chats = bucket.chats + 1;
        }
        if ("POLICY".equals(trace.intent())) {
            if (trace.retrievalHit()) {
                bucket.policyHits = bucket.policyHits + 1;
            } else {
                bucket.policyMisses = bucket.policyMisses + 1;
            }
        }
        if (trace.tools() != null) {
            for (String tool : trace.tools()) {
                if (tool == null || tool.isBlank()) {
                    continue;
                }
                bucket.tools.merge(tool, 1, Integer::sum);
                if (isReturnTool(tool)) {
                    if (trace.errorCode() == null) {
                        bucket.writeReturns = bucket.writeReturns + 1;
                    } else {
                        bucket.writeFails = bucket.writeFails + 1;
                    }
                }
                if (isCancelTool(tool)) {
                    if (trace.errorCode() == null) {
                        bucket.writeCancels = bucket.writeCancels + 1;
                    } else {
                        bucket.writeFails = bucket.writeFails + 1;
                    }
                }
                if (isChangeAddressTool(tool)) {
                    if (trace.errorCode() == null) {
                        bucket.writeAddressChanges = bucket.writeAddressChanges + 1;
                    } else {
                        bucket.writeFails = bucket.writeFails + 1;
                    }
                }
            }
        }
        if (trace.errorCode() != null && !syntheticWrite) {
            bucket.toolErrors = bucket.toolErrors + 1;
        }
    }

    public DayBucket today() {
        String day = LocalDate.now(ZONE).toString();
        return redis != null ? loadRedis(day) : load(day);
    }

    private DayBucket loadRedis(String day) {
        DayBucket bucket = DayBucket.empty(day);
        Map<Object, Object> entries = redis.opsForHash().entries(HASH_PREFIX + day);
        if (entries == null || entries.isEmpty()) {
            return bucket;
        }
        for (Map.Entry<Object, Object> entry : entries.entrySet()) {
            String k = String.valueOf(entry.getKey());
            int v = Integer.parseInt(String.valueOf(entry.getValue()));
            if (k.startsWith(TOOL_FIELD_PREFIX)) {
                bucket.tools.put(k.substring(TOOL_FIELD_PREFIX.length()), v);
                continue;
            }
            switch (k) {
                case "chats" -> bucket.chats = v;
                case "policyHits" -> bucket.policyHits = v;
                case "policyMisses" -> bucket.policyMisses = v;
                case "writeReturns" -> bucket.writeReturns = v;
                case "writeCancels" -> bucket.writeCancels = v;
                case "writeAddressChanges" -> bucket.writeAddressChanges = v;
                case "writeFails" -> bucket.writeFails = v;
                case "toolErrors" -> bucket.toolErrors = v;
                default -> {
                }
            }
        }
        return bucket;
    }

    public Map<String, Object> summary() {
        DayBucket bucket = today();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("day", bucket.day);
        map.put("chats", bucket.chats);
        map.put("policyHits", bucket.policyHits);
        map.put("policyMisses", bucket.policyMisses);
        map.put("writeReturns", bucket.writeReturns);
        map.put("writeCancels", bucket.writeCancels);
        map.put("writeAddressChanges", bucket.writeAddressChanges);
        map.put("writeFails", bucket.writeFails);
        map.put("toolErrors", bucket.toolErrors);
        map.put("tools", Map.copyOf(bucket.tools));
        return map;
    }

    private DayBucket load(String day) {
        String json = store.get(KEY_PREFIX + day);
        if (json == null) {
            return DayBucket.empty(day);
        }
        try {
            DayBucket bucket = objectMapper.readValue(json, DayBucket.class);
            if (bucket == null) {
                return DayBucket.empty(day);
            }
            if (bucket.tools == null) {
                bucket.tools = new LinkedHashMap<>();
            }
            bucket.day = day;
            return bucket;
        } catch (JsonProcessingException exception) {
            return DayBucket.empty(day);
        }
    }

    private void save(String day, DayBucket bucket) {
        try {
            store.save(KEY_PREFIX + day, objectMapper.writeValueAsString(bucket), TTL);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static boolean isSyntheticWriteTrace(TurnTrace trace) {
        if (trace.tools() == null) {
            return false;
        }
        return trace.tools().contains("apply_return")
                || trace.tools().contains("cancel_order")
                || trace.tools().contains("change_address");
    }

    /** 仅统计 recordConfirm 合成名，避免与对话里的 prepare_* 重复加计。 */
    private static boolean isReturnTool(String tool) {
        return "apply_return".equals(tool);
    }

    private static boolean isCancelTool(String tool) {
        return "cancel_order".equals(tool);
    }

    private static boolean isChangeAddressTool(String tool) {
        return "change_address".equals(tool);
    }

    public static final class DayBucket {
        public String day;
        public int chats;
        public int policyHits;
        public int policyMisses;
        @JsonAlias("confirmReturns")
        public int writeReturns;
        @JsonAlias("confirmCancels")
        public int writeCancels;
        public int writeAddressChanges;
        @JsonAlias("confirmFails")
        public int writeFails;
        public int toolErrors;
        public Map<String, Integer> tools = new LinkedHashMap<>();

        static DayBucket empty(String day) {
            DayBucket bucket = new DayBucket();
            bucket.day = day;
            return bucket;
        }
    }
}
