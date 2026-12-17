package com.booth.agent.knowledge;

import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.support.Props;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiEmbeddingClientTest {

    @Test
    void embeddingsUrlAppendsV1OnceAndSupportsVersionedPaths() {
        assertEquals("https://api.openai.com/v1/embeddings",
                OpenAiEmbeddingClient.embeddingsUrl("https://api.openai.com"));
        assertEquals("https://api.openai.com/v1/embeddings",
                OpenAiEmbeddingClient.embeddingsUrl("https://api.openai.com/v1"));
        assertEquals("https://open.bigmodel.cn/api/paas/v4/embeddings",
                OpenAiEmbeddingClient.embeddingsUrl("https://open.bigmodel.cn/api/paas/v4"));
        assertEquals("https://open.bigmodel.cn/api/paas/v4/embeddings",
                OpenAiEmbeddingClient.embeddingsUrl("https://open.bigmodel.cn/api/paas/v4/"));
    }

    @Test
    void readsFixedDimensionVector() throws Exception {
        String values = IntStream.range(0, 256)
                .mapToObj(i -> String.format(Locale.US, "%.1f", i == 0 ? 1.0 : 0.0))
                .collect(Collectors.joining(","));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            byte[] response = ("{\"data\":[{\"embedding\":[" + values + "]}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            BoothAgentProperties properties = new BoothAgentProperties(
                    "http://127.0.0.1:9",
                    new BoothAgentProperties.Agent(
                            Props.rules().agent().confirmTtl(),
                            1,
                            0.72,
                            4,
                            2,
                            new BoothAgentProperties.Agent.Llm(true, "http://127.0.0.1:" + port, "sk-test", "gpt-4o-mini"),
                            new BoothAgentProperties.Agent.Embedding("openai", "text-embedding-3-small", 256),
                            BoothAgentProperties.Agent.Governance.defaults(),
                            BoothAgentProperties.Agent.Support.defaults(),
                            BoothAgentProperties.Agent.Skills.defaults()
                    ));
            float[] vector = new OpenAiEmbeddingClient(properties).embed("七天无理由");
            assertEquals(256, vector.length);
            assertTrue(Math.abs(vector[0] - 1.0f) < 0.0001f);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void usesIndependentEmbeddingBaseUrlAndApiKeyWhenConfigured() throws Exception {
        String values = IntStream.range(0, 256)
                .mapToObj(i -> String.format(Locale.US, "%.1f", i == 1 ? 1.0 : 0.0))
                .collect(Collectors.joining(","));
        AtomicReference<String> seenAuth = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            seenAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = ("{\"data\":[{\"embedding\":[" + values + "]}]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            BoothAgentProperties properties = new BoothAgentProperties(
                    "http://127.0.0.1:9",
                    new BoothAgentProperties.Agent(
                            Props.rules().agent().confirmTtl(),
                            1,
                            0.72,
                            4,
                            2,
                            new BoothAgentProperties.Agent.Llm(true, "https://api.deepseek.com", "sk-deepseek", "deepseek-chat"),
                            new BoothAgentProperties.Agent.Embedding("openai", "text-embedding-3-small", 256,
                                    "http://127.0.0.1:" + port, "sk-embed-only"),
                            BoothAgentProperties.Agent.Governance.defaults(),
                            BoothAgentProperties.Agent.Support.defaults(),
                            BoothAgentProperties.Agent.Skills.defaults()
                    ));
            float[] vector = new OpenAiEmbeddingClient(properties).embed("运费险");
            assertEquals("Bearer sk-embed-only", seenAuth.get());
            assertTrue(Math.abs(vector[1] - 1.0f) < 0.0001f);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void embedBatchSendsArrayInSlicesAndOrdersByIndex() throws Exception {
        String v0 = IntStream.range(0, 256).mapToObj(i -> i == 0 ? "1.0" : "0.0").collect(Collectors.joining(","));
        String v1 = IntStream.range(0, 256).mapToObj(i -> i == 1 ? "1.0" : "0.0").collect(Collectors.joining(","));
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            calls.incrementAndGet();
            String body = "{\"data\":[{\"index\":1,\"embedding\":[" + v1 + "]},{\"index\":0,\"embedding\":[" + v0 + "]}]}";
            byte[] response = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            BoothAgentProperties properties = new BoothAgentProperties(
                    "http://127.0.0.1:9",
                    new BoothAgentProperties.Agent(
                            Props.rules().agent().confirmTtl(),
                            1,
                            0.72,
                            4,
                            2,
                            new BoothAgentProperties.Agent.Llm(true, "http://127.0.0.1:" + port, "sk-test", "gpt-4o-mini"),
                            new BoothAgentProperties.Agent.Embedding("openai", "text-embedding-3-small", 256),
                            BoothAgentProperties.Agent.Governance.defaults(),
                            BoothAgentProperties.Agent.Support.defaults(),
                            BoothAgentProperties.Agent.Skills.defaults()
                    ));
            List<float[]> vectors = new OpenAiEmbeddingClient(properties).embedBatch(List.of("第一段", "第二段"));
            assertEquals(1, calls.get());
            assertEquals(2, vectors.size());
            assertTrue(Math.abs(vectors.get(0)[0] - 1.0f) < 0.0001f);
            assertTrue(Math.abs(vectors.get(1)[1] - 1.0f) < 0.0001f);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void retriesWithoutDimensionsWhenProviderRejectsDimensionsParameter() throws Exception {
        String values1024 = IntStream.range(0, 1024)
                .mapToObj(i -> i == 2 ? "3.0" : (i == 3 ? "4.0" : "0.0"))
                .collect(Collectors.joining(","));
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            calls.incrementAndGet();
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            byte[] response;
            int status;
            if (reqBody.contains("\"dimensions\"")) {
                status = 400;
                response = "{\"code\":20015,\"message\":\"dimensions is not supported\"}"
                        .getBytes(StandardCharsets.UTF_8);
            } else {
                status = 200;
                response = ("{\"data\":[{\"index\":0,\"embedding\":[" + values1024 + "]}]}")
                        .getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            BoothAgentProperties properties = new BoothAgentProperties(
                    "http://127.0.0.1:9",
                    new BoothAgentProperties.Agent(
                            Props.rules().agent().confirmTtl(),
                            1,
                            0.72,
                            4,
                            2,
                            new BoothAgentProperties.Agent.Llm(true, "https://api.deepseek.com", "sk-ds", "deepseek-flash"),
                            new BoothAgentProperties.Agent.Embedding("openai", "BAAI/bge-m3", 256,
                                    "http://127.0.0.1:" + port, "sk-sf"),
                            BoothAgentProperties.Agent.Governance.defaults(),
                            BoothAgentProperties.Agent.Support.defaults(),
                            BoothAgentProperties.Agent.Skills.defaults()
                    ));
            OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(properties);
            float[] v1 = client.embed("七天无理由");
            assertEquals(256, v1.length);
            assertTrue(Math.abs(v1[2] - 0.6f) < 0.0001f);
            assertTrue(Math.abs(v1[3] - 0.8f) < 0.0001f);
            assertEquals(2, calls.get());

            float[] v2 = client.embed("运费险");
            assertEquals(256, v2.length);
            assertEquals(3, calls.get());
        } finally {
            server.stop(0);
        }
    }
}
