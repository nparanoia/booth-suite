package com.booth.agent.llm;

import com.booth.agent.common.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 运行时多模型渠道注册表：支持多供应商同时接入、按请求指定渠道/模型、管理员全局热切换及主备自动容灾。
 */
@Slf4j
public class LlmProviderRegistry {

    private static final Pattern MODEL_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9._:/-]{1,64}$");

    private final Map<String, ProviderEntry> entries;
    private final boolean fallbackEnabled;
    private final BooleanSupplier modelEnabledSupplier;
    private final AtomicReference<ActiveSelection> activeSelection;

    private LlmProviderRegistry(Map<String, ProviderEntry> entries,
                                String preferredActiveProvider,
                                boolean fallbackEnabled,
                                BooleanSupplier modelEnabledSupplier) {
        this.entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        this.fallbackEnabled = fallbackEnabled;
        this.modelEnabledSupplier = modelEnabledSupplier != null ? modelEnabledSupplier : () -> !entries.isEmpty();
        ActiveSelection initial = selectInitial(this.entries, preferredActiveProvider);
        this.activeSelection = new AtomicReference<>(initial);
    }

    public static LlmProviderRegistry create(List<ProviderRegistration> registrations,
                                             String preferredActiveProvider,
                                             boolean fallbackEnabled,
                                             BooleanSupplier modelEnabledSupplier) {
        Map<String, ProviderEntry> map = new LinkedHashMap<>();
        if (registrations != null) {
            for (ProviderRegistration reg : registrations) {
                if (reg == null || !StringUtils.hasText(reg.id()) || reg.defaultClient() == null) {
                    continue;
                }
                String id = normalizeId(reg.id());
                String label = StringUtils.hasText(reg.label()) ? reg.label().trim() : id;
                String defaultModel = StringUtils.hasText(reg.defaultModel()) ? reg.defaultModel().trim() : "";
                List<String> models = normalizeModels(defaultModel, reg.models());
                map.put(id, new ProviderEntry(
                        id, label, defaultModel, models, reg.defaultClient(), reg.modelClientFactory()));
            }
        }
        return new LlmProviderRegistry(map, preferredActiveProvider, fallbackEnabled, modelEnabledSupplier);
    }

    public static LlmProviderRegistry forTests(Map<String, TestProvider> providers,
                                               String activeProvider,
                                               boolean fallbackEnabled) {
        List<ProviderRegistration> list = new ArrayList<>();
        if (providers != null) {
            providers.forEach((id, spec) -> {
                if (spec != null) {
                    list.add(new ProviderRegistration(
                            id, spec.label(), spec.defaultModel(), spec.models(),
                            spec.defaultClient(), spec.modelClientFactory()));
                }
            });
        }
        return create(list, activeProvider, fallbackEnabled, () -> !list.isEmpty());
    }

    public boolean hasProviders() {
        return !entries.isEmpty();
    }

    public boolean isFallbackEnabled() {
        return fallbackEnabled;
    }

    public String activeProviderId() {
        ActiveSelection current = activeSelection.get();
        return current == null ? "" : current.providerId();
    }

    public String activeModel() {
        ActiveSelection current = activeSelection.get();
        return current == null ? "" : current.model();
    }

    public List<String> providerIds() {
        return List.copyOf(entries.keySet());
    }

    public Map<String, Object> publicCatalog() {
        ActiveSelection current = activeSelection.get();
        List<Map<String, Object>> providerViews = new ArrayList<>(entries.size());
        for (ProviderEntry entry : entries.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", entry.id());
            item.put("label", entry.label());
            item.put("model", entry.defaultModel());
            item.put("models", entry.models());
            providerViews.add(item);
        }
        boolean enabled = modelEnabledSupplier.getAsBoolean() && !entries.isEmpty();
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("enabled", enabled);
        catalog.put("activeProvider", current == null ? "" : current.providerId());
        catalog.put("activeModel", current == null ? "" : current.model());
        catalog.put("fallbackEnabled", fallbackEnabled);
        catalog.put("providers", providerViews);
        return catalog;
    }

    public Map<String, Object> switchActive(String providerId, String model) {
        if (!StringUtils.hasText(providerId)) {
            throw new ApiException(400, 40000, "provider 不能为空");
        }
        String normalizedId = normalizeId(providerId);
        ProviderEntry entry = entries.get(normalizedId);
        if (entry == null) {
            throw new ApiException(400, 40000,
                    "未配置或不支持的模型渠道: " + normalizedId + "，可用渠道: " + entries.keySet());
        }
        String resolvedModel = resolveModelName(entry, model);
        // 预先构建对应模型客户端以验证/缓存，确保后续请求立即可用
        entry.clientForModel(resolvedModel);
        activeSelection.set(new ActiveSelection(entry.id(), resolvedModel));
        log.info("全局默认模型渠道已热切换为 provider={}, model={}", entry.id(), resolvedModel);
        return publicCatalog();
    }

    public List<InvocationTarget> resolveChain(String requestedProvider, String requestedModel) {
        if (entries.isEmpty()) {
            return List.of();
        }
        String trimmedModel = StringUtils.hasText(requestedModel) ? validateModelName(requestedModel) : null;
        ProviderEntry primary;
        String primaryModel;
        if (StringUtils.hasText(requestedProvider)) {
            String normalizedId = normalizeId(requestedProvider);
            primary = entries.get(normalizedId);
            if (primary == null) {
                throw new ApiException(400, 40000,
                        "未配置或不支持的模型渠道: " + normalizedId + "，可用渠道: " + entries.keySet());
            }
            primaryModel = trimmedModel != null ? trimmedModel : primary.defaultModel();
        } else {
            ActiveSelection current = activeSelection.get();
            primary = current == null ? entries.values().iterator().next() : entries.get(current.providerId());
            if (primary == null) {
                primary = entries.values().iterator().next();
            }
            String fallbackModel = current != null && primary.id().equals(current.providerId())
                    ? current.model() : primary.defaultModel();
            primaryModel = trimmedModel != null ? trimmedModel : fallbackModel;
        }

        List<InvocationTarget> chain = new ArrayList<>(entries.size());
        chain.add(new InvocationTarget(
                primary.id(), primary.label(), primaryModel, primary.clientForModel(primaryModel)));
        if (fallbackEnabled) {
            for (ProviderEntry backup : entries.values()) {
                if (!backup.id().equals(primary.id())) {
                    chain.add(new InvocationTarget(
                            backup.id(), backup.label(), backup.defaultModel(), backup.defaultClient()));
                }
            }
        }
        return chain;
    }

    private static ActiveSelection selectInitial(Map<String, ProviderEntry> entries, String preferred) {
        if (entries.isEmpty()) {
            return new ActiveSelection("", "");
        }
        if (StringUtils.hasText(preferred)) {
            String normalized = normalizeId(preferred);
            ProviderEntry matched = entries.get(normalized);
            if (matched != null) {
                return new ActiveSelection(matched.id(), matched.defaultModel());
            }
            log.warn("配置的默认渠道 {} 不可用或未填写密钥，已自动回退到可用渠道 {}", normalized, entries.keySet());
        }
        ProviderEntry first = entries.values().iterator().next();
        return new ActiveSelection(first.id(), first.defaultModel());
    }

    private static String resolveModelName(ProviderEntry entry, String model) {
        if (!StringUtils.hasText(model)) {
            return entry.defaultModel();
        }
        return validateModelName(model);
    }

    private static String validateModelName(String rawModel) {
        String trimmed = rawModel.trim();
        if (!MODEL_NAME_PATTERN.matcher(trimmed).matches()) {
            throw new ApiException(400, 40000, "模型名称格式不合法");
        }
        return trimmed;
    }

    private static String normalizeId(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> normalizeModels(String defaultModel, List<String> configured) {
        List<String> list = new ArrayList<>();
        if (StringUtils.hasText(defaultModel)) {
            list.add(defaultModel.trim());
        }
        if (configured != null) {
            for (String m : configured) {
                if (StringUtils.hasText(m)) {
                    String trimmed = m.trim();
                    if (!list.contains(trimmed)) {
                        list.add(trimmed);
                    }
                }
            }
        }
        return List.copyOf(list);
    }

    public record InvocationTarget(String providerId, String label, String model, ChatClient client) {
    }

    public record ProviderRegistration(
            String id,
            String label,
            String defaultModel,
            List<String> models,
            ChatClient defaultClient,
            Function<String, ChatClient> modelClientFactory
    ) {
    }

    public record TestProvider(
            String label,
            String defaultModel,
            List<String> models,
            ChatClient defaultClient,
            Function<String, ChatClient> modelClientFactory
    ) {
        public TestProvider(String label, String defaultModel, ChatClient client) {
            this(label, defaultModel, List.of(defaultModel), client, null);
        }
    }

    private record ActiveSelection(String providerId, String model) {
    }

    private static final class ProviderEntry {
        private final String id;
        private final String label;
        private final String defaultModel;
        private final List<String> models;
        private final ChatClient defaultClient;
        private final Function<String, ChatClient> modelClientFactory;
        private final ConcurrentHashMap<String, ChatClient> modelClients = new ConcurrentHashMap<>();

        private ProviderEntry(String id, String label, String defaultModel, List<String> models,
                              ChatClient defaultClient, Function<String, ChatClient> modelClientFactory) {
            this.id = id;
            this.label = label;
            this.defaultModel = defaultModel;
            this.models = models;
            this.defaultClient = Objects.requireNonNull(defaultClient, "defaultClient");
            this.modelClientFactory = modelClientFactory;
        }

        private String id() {
            return id;
        }

        private String label() {
            return label;
        }

        private String defaultModel() {
            return defaultModel;
        }

        private List<String> models() {
            return models;
        }

        private ChatClient defaultClient() {
            return defaultClient;
        }

        private ChatClient clientForModel(String model) {
            if (!StringUtils.hasText(model) || model.trim().equals(defaultModel)) {
                return defaultClient;
            }
            if (modelClientFactory == null) {
                return defaultClient;
            }
            return modelClients.computeIfAbsent(model.trim(), modelClientFactory);
        }
    }
}
