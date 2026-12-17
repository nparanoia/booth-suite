package com.booth.agent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@ConfigurationProperties(prefix = "booth")
public record BoothAgentProperties(
        String gatewayBaseUrl,
        Agent agent
) {
    public static boolean isUsableApiKey(String apiKey) {
        return apiKey != null && !apiKey.isBlank() && !"sk-local-disabled".equals(apiKey.trim());
    }

    public boolean modelEnabled() {
        if (agent == null || agent.llm() == null || !agent.llm().enabled()) {
            return false;
        }
        if (isUsableApiKey(agent.llm().apiKey())) {
            return true;
        }
        return agent.llm().providers().values().stream().anyMatch(Agent.Llm.ProviderSpec::configured);
    }

    public boolean embeddingModelEnabled() {
        if (agent == null) {
            return false;
        }
        String apiKey = effectiveEmbeddingApiKey();
        if (!isUsableApiKey(apiKey)) {
            return false;
        }
        Agent.Embedding embedding = agent.embedding();
        if (embedding == null || embedding.provider() == null || embedding.provider().isBlank()) {
            return true;
        }
        String provider = embedding.provider().trim().toLowerCase();
        return "auto".equals(provider) || "openai".equals(provider);
    }

    public String effectiveEmbeddingBaseUrl() {
        if (agent != null && agent.embedding() != null
                && agent.embedding().baseUrl() != null && !agent.embedding().baseUrl().isBlank()) {
            return agent.embedding().baseUrl().trim();
        }
        return agent != null && agent.llm() != null ? agent.llm().baseUrl() : null;
    }

    public String effectiveEmbeddingApiKey() {
        if (agent != null && agent.embedding() != null
                && agent.embedding().apiKey() != null && !agent.embedding().apiKey().isBlank()) {
            return agent.embedding().apiKey().trim();
        }
        return agent != null && agent.llm() != null ? agent.llm().apiKey() : null;
    }

    public record Agent(
            Duration confirmTtl,
            int knowledgeMinScore,
            double vectorMinScore,
            int maxToolSteps,
            int timeoutRetries,
            Llm llm,
            Embedding embedding,
            Governance governance,
            Support support,
            Skills skills
    ) {
        public Agent {
            if (knowledgeMinScore < 1) {
                throw new IllegalArgumentException("knowledgeMinScore 至少为 1");
            }
            if (vectorMinScore <= 0 || vectorMinScore >= 1) {
                throw new IllegalArgumentException("vectorMinScore 必须在 0 和 1 之间");
            }
            if (maxToolSteps < 1 || maxToolSteps > 12) {
                throw new IllegalArgumentException("maxToolSteps 必须在 1 到 12 之间");
            }
            if (timeoutRetries < 0 || timeoutRetries > 2) {
                throw new IllegalArgumentException("timeoutRetries 必须在 0 到 2 之间");
            }
            if (llm == null) {
                throw new IllegalArgumentException("llm 配置不能为空");
            }
            if (embedding == null) {
                embedding = new Embedding("auto", "text-embedding-3-small", 256);
            }
            if (embedding.dimensions() != 256) {
                throw new IllegalArgumentException("embedding.dimensions 必须是 256，和知识库表一致");
            }
            if (governance == null) {
                governance = Governance.defaults();
            }
            if (support == null) {
                support = Support.defaults();
            }
            if (skills == null) {
                skills = Skills.defaults();
            }
        }

        public record Llm(
                boolean enabled,
                String baseUrl,
                String apiKey,
                String model,
                String completionsPath,
                String activeProvider,
                Boolean fallbackEnabled,
                Map<String, ProviderSpec> providers
        ) {
            @ConstructorBinding
            public Llm {
                baseUrl = baseUrl == null ? "" : baseUrl.trim();
                apiKey = apiKey == null ? "" : apiKey.trim();
                model = model == null ? "" : model.trim();
                completionsPath = (completionsPath == null || completionsPath.isBlank())
                        ? "/v1/chat/completions" : completionsPath.trim();
                activeProvider = activeProvider == null ? "" : activeProvider.trim().toLowerCase(Locale.ROOT);
                fallbackEnabled = fallbackEnabled == null ? Boolean.TRUE : fallbackEnabled;
                Map<String, ProviderSpec> normalized = new LinkedHashMap<>();
                if (providers != null) {
                    providers.forEach((rawKey, spec) -> {
                        if (rawKey != null && !rawKey.isBlank() && spec != null) {
                            normalized.put(rawKey.trim().toLowerCase(Locale.ROOT), spec);
                        }
                    });
                }
                providers = Collections.unmodifiableMap(normalized);
            }

            public Llm(boolean enabled, String baseUrl, String apiKey, String model) {
                this(enabled, baseUrl, apiKey, model, "/v1/chat/completions", "", Boolean.TRUE, Map.of());
            }

            public boolean isFallbackEnabled() {
                return !Boolean.FALSE.equals(fallbackEnabled);
            }

            public record ProviderSpec(
                    String label,
                    String baseUrl,
                    String apiKey,
                    String completionsPath,
                    String model,
                    List<String> models
            ) {
                @ConstructorBinding
                public ProviderSpec {
                    label = label == null ? "" : label.trim();
                    baseUrl = baseUrl == null ? "" : baseUrl.trim();
                    apiKey = apiKey == null ? "" : apiKey.trim();
                    completionsPath = (completionsPath == null || completionsPath.isBlank())
                            ? "/v1/chat/completions" : completionsPath.trim();
                    model = model == null ? "" : model.trim();
                    List<String> normalizedModels = new ArrayList<>();
                    if (!model.isBlank()) {
                        normalizedModels.add(model);
                    }
                    if (models != null) {
                        for (String candidate : models) {
                            if (candidate != null && !candidate.isBlank()) {
                                String trimmed = candidate.trim();
                                if (!normalizedModels.contains(trimmed)) {
                                    normalizedModels.add(trimmed);
                                }
                            }
                        }
                    }
                    models = List.copyOf(normalizedModels);
                }

                public boolean configured() {
                    return isUsableApiKey(apiKey) && !baseUrl.isBlank() && !model.isBlank();
                }
            }
        }

        public record Embedding(String provider, String model, int dimensions, String baseUrl, String apiKey) {
            @ConstructorBinding
            public Embedding {
            }

            public Embedding(String provider, String model, int dimensions) {
                this(provider, model, dimensions, null, null);
            }
        }

        public record Governance(
                int maxConcurrentPerUser,
                int maxRequestsPerMinute,
                Duration toolTimeout,
                int requestDedupSeconds,
                boolean writeCircuitOpen
        ) {
            public static Governance defaults() {
                return new Governance(3, 30, Duration.ofSeconds(8), 2, false);
            }

            public Governance {
                if (maxConcurrentPerUser < 1 || maxConcurrentPerUser > 20) {
                    throw new IllegalArgumentException("maxConcurrentPerUser 必须在 1 到 20");
                }
                if (maxRequestsPerMinute < 1 || maxRequestsPerMinute > 600) {
                    throw new IllegalArgumentException("maxRequestsPerMinute 必须在 1 到 600");
                }
                if (toolTimeout == null || toolTimeout.isNegative() || toolTimeout.isZero()) {
                    toolTimeout = Duration.ofSeconds(8);
                }
                if (requestDedupSeconds < 0 || requestDedupSeconds > 60) {
                    requestDedupSeconds = 2;
                }
            }
        }

        public record Support(
                String humanPhone,
                String humanHours,
                int chatRetentionDays,
                Duration sessionIdle
        ) {
            public static Support defaults() {
                return new Support("400-800-8820", "工作日 10:00-18:00（非实时在线，请留言或稍后再拨）", 90, Duration.ofHours(24));
            }

            public Support {
                if (humanPhone == null || humanPhone.isBlank()) {
                    humanPhone = "400-800-8820";
                }
                if (humanHours == null || humanHours.isBlank()) {
                    humanHours = "工作日 10:00-18:00";
                }
                if (chatRetentionDays < 7) {
                    chatRetentionDays = 7;
                }
                if (sessionIdle == null || sessionIdle.isNegative() || sessionIdle.isZero()) {
                    sessionIdle = Duration.ofHours(24);
                }
            }
        }

        public record Skills(boolean changeAddressEnabled, boolean humanTransferEnabled) {
            public static Skills defaults() {
                return new Skills(true, true);
            }
        }
    }
}
