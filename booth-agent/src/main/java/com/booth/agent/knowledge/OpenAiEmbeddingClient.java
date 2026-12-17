package com.booth.agent.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.config.BoothAgentProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** OpenAI 兼容 embeddings。请求维度固定 256，与 pgvector 列一致；支持分批请求。 */
@Slf4j
public final class OpenAiEmbeddingClient implements TextEmbedder {

    private static final int BATCH_SIZE = 16;

    private final RestClient restClient;
    private final BoothAgentProperties properties;
    private final AtomicBoolean warnedDimMismatch = new AtomicBoolean(false);
    private final AtomicBoolean omitDimensions = new AtomicBoolean(false);

    public OpenAiEmbeddingClient(BoothAgentProperties properties) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(60));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.properties = properties;
    }

    @Override
    public String name() {
        BoothAgentProperties.Agent.Embedding embedding = properties.agent().embedding();
        return "openai:" + (embedding == null || embedding.model() == null ? "unknown" : embedding.model());
    }

    @Override
    public float[] embed(String text) {
        List<float[]> batch = embedBatch(List.of(text == null ? "" : text));
        return batch.get(0);
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        String baseUrl = properties.effectiveEmbeddingBaseUrl();
        String apiKey = properties.effectiveEmbeddingApiKey();
        BoothAgentProperties.Agent.Embedding embedding = properties.agent().embedding();
        if (!StringUtils.hasText(apiKey)) {
            throw new IllegalStateException("未配置 embedding 密钥");
        }
        String model = embedding == null || !StringUtils.hasText(embedding.model())
                ? "text-embedding-3-small" : embedding.model().trim();
        List<float[]> all = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += BATCH_SIZE) {
            int end = Math.min(start + BATCH_SIZE, texts.size());
            List<String> slice = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                String t = texts.get(i);
                slice.add(t == null ? "" : t);
            }
            all.addAll(requestSlice(baseUrl, apiKey.trim(), model, slice, !omitDimensions.get()));
        }
        return all;
    }

    private List<float[]> requestSlice(String baseUrl, String apiKey, String model,
                                       List<String> slice, boolean sendDimensions) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", slice.size() == 1 ? slice.get(0) : slice);
        if (sendDimensions) {
            body.put("dimensions", TextEmbedder.DIMENSION);
        }
        JsonNode root;
        try {
            root = restClient.post()
                    .uri(embeddingsUrl(baseUrl))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException exception) {
            if (sendDimensions && exception.getStatusCode().value() == 400) {
                omitDimensions.set(true);
                log.info("embedding provider rejected dimensions parameter (400), retrying without dimensions");
                return requestSlice(baseUrl, apiKey, model, slice, false);
            }
            throw exception;
        }
        JsonNode data = root == null ? null : root.path("data");
        if (data == null || !data.isArray() || data.size() < slice.size()) {
            throw new IllegalStateException("embedding 返回为空或数量不足");
        }
        float[][] ordered = new float[slice.size()][];
        for (int i = 0; i < data.size(); i++) {
            JsonNode entry = data.get(i);
            int index = entry.path("index").asInt(i);
            if (index < 0 || index >= slice.size()) {
                continue;
            }
            ordered[index] = toVector(entry.path("embedding"));
        }
        List<float[]> vectors = new ArrayList<>(slice.size());
        for (int i = 0; i < slice.size(); i++) {
            if (ordered[i] == null) {
                throw new IllegalStateException("embedding 返回缺少 index=" + i);
            }
            vectors.add(ordered[i]);
        }
        return vectors;
    }

    private float[] toVector(JsonNode values) {
        if (values == null || !values.isArray() || values.isEmpty()) {
            throw new IllegalStateException("embedding 返回为空");
        }
        if (values.size() != TextEmbedder.DIMENSION && warnedDimMismatch.compareAndSet(false, true)) {
            log.warn("embedding provider returned {} dimensions, adapting to schema vector({})",
                    values.size(), TextEmbedder.DIMENSION);
        }
        float[] vector = new float[TextEmbedder.DIMENSION];
        int length = Math.min(TextEmbedder.DIMENSION, values.size());
        for (int i = 0; i < length; i++) {
            vector[i] = (float) values.get(i).asDouble();
        }
        normalize(vector);
        return vector;
    }

    static String embeddingsUrl(String baseUrl) {
        String base = baseUrl == null ? "https://api.openai.com" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.matches(".*/v\\d+$")) {
            return base + "/embeddings";
        }
        return base + "/v1/embeddings";
    }

    private static void normalize(float[] vector) {
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        norm = Math.sqrt(norm);
        if (norm == 0) {
            return;
        }
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (float) (vector[i] / norm);
        }
    }
}
