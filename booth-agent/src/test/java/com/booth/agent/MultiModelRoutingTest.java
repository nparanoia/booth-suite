package com.booth.agent;

import com.booth.agent.chat.ChatListener;
import com.booth.agent.chat.ChatOrchestrator;
import com.booth.agent.chat.ChatRequest;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.chat.ChatRun;
import com.booth.agent.chat.EntryOrderBinder;
import com.booth.agent.chat.RuleChatService;
import com.booth.agent.common.ApiException;
import com.booth.agent.common.Result;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.config.SpringAiConfig;
import com.booth.agent.intent.IntentRouter;
import com.booth.agent.knowledge.NgramEmbedder;
import com.booth.agent.llm.LlmProviderRegistry;
import com.booth.agent.llm.LlmToolLoop;
import com.booth.agent.llm.MemberAssistantTools;
import com.booth.agent.ops.OpsAuthService;
import com.booth.agent.ops.OpsController;
import com.booth.agent.support.FakeStore;
import com.booth.agent.support.Harness;
import com.booth.agent.support.InMemoryConfirmStore;
import com.booth.agent.support.Props;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import reactor.core.publisher.Flux;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MultiModelRoutingTest {

    private static final String MEMBER = "Bearer m-multi-model";

    @Test
    void multiProviderPropsRecognizeConfiguredProvidersWithoutLeakingKeys() {
        Map<String, BoothAgentProperties.Agent.Llm.ProviderSpec> providers = new LinkedHashMap<>();
        providers.put("deepseek", new BoothAgentProperties.Agent.Llm.ProviderSpec(
                "DeepSeek", "https://api.deepseek.com", "sk-secret-deepseek",
                "/v1/chat/completions", "deepseek-flash", List.of("deepseek-flash", "deepseek-v4-pro")));
        providers.put("glm", new BoothAgentProperties.Agent.Llm.ProviderSpec(
                "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "sk-secret-glm",
                "/chat/completions", "glm-4.5-flash", List.of("glm-4.5-flash", "glm-5.3-flash")));

        BoothAgentProperties props = new BoothAgentProperties(
                "http://127.0.0.1:9",
                new BoothAgentProperties.Agent(
                        Duration.ofMinutes(10),
                        1,
                        0.72,
                        6,
                        2,
                        new BoothAgentProperties.Agent.Llm(
                                true,
                                "https://api.openai.com",
                                "sk-local-disabled",
                                "gpt-4o-mini",
                                "/v1/chat/completions",
                                "deepseek",
                                true,
                                providers
                        ),
                        new BoothAgentProperties.Agent.Embedding("ngram", "text-embedding-3-small", 256),
                        BoothAgentProperties.Agent.Governance.defaults(),
                        BoothAgentProperties.Agent.Support.defaults(),
                        BoothAgentProperties.Agent.Skills.defaults()
                )
        );
        assertTrue(props.modelEnabled());
        assertFalse(BoothAgentProperties.isUsableApiKey("sk-local-disabled"));

        ChatModel dummyModel = fixedTextModel("你好，请问有什么可以帮您？");
        ChatClient client = ChatClient.builder(dummyModel).build();
        LlmProviderRegistry registry = LlmProviderRegistry.forTests(Map.of(
                "deepseek", new LlmProviderRegistry.TestProvider("DeepSeek", "deepseek-flash", client),
                "glm", new LlmProviderRegistry.TestProvider("智谱 GLM", "glm-4.5-flash", client)
        ), "deepseek", true);

        Map<String, Object> catalog = registry.publicCatalog();
        String serialized = catalog.toString();
        assertFalse(serialized.contains("sk-secret-deepseek"));
        assertFalse(serialized.contains("sk-secret-glm"));
        assertEquals("deepseek", catalog.get("activeProvider"));
        assertEquals("deepseek-flash", catalog.get("activeModel"));
    }

    @Test
    void supportsPerRequestSwitchAndGlobalHotSwitchWithoutRestart() throws Exception {
        Harness base = new Harness(Props.llm(), new InMemoryConfirmStore(), new FakeStore(), null, new NgramEmbedder());
        MemberAssistantTools tools = new MemberAssistantTools(base.executor);

        ChatClient deepSeekClient = ChatClient.builder(fixedTextModel("来自 DeepSeek 的问候"))
                .defaultSystem(SpringAiConfig.SYSTEM)
                .defaultTools(tools)
                .build();
        ChatClient glmDefaultClient = ChatClient.builder(fixedTextModel("来自 GLM 4.5 的问候"))
                .defaultSystem(SpringAiConfig.SYSTEM)
                .defaultTools(tools)
                .build();
        ChatClient glm53Client = ChatClient.builder(fixedTextModel("来自 GLM 5.3 的问候"))
                .defaultSystem(SpringAiConfig.SYSTEM)
                .defaultTools(tools)
                .build();

        Map<String, LlmProviderRegistry.TestProvider> providers = new LinkedHashMap<>();
        providers.put("deepseek", new LlmProviderRegistry.TestProvider(
                "DeepSeek", "deepseek-flash", List.of("deepseek-flash", "deepseek-v4-pro"), deepSeekClient, null));
        providers.put("glm", new LlmProviderRegistry.TestProvider(
                "智谱 GLM", "glm-4.5-flash", List.of("glm-4.5-flash", "glm-5.3-flash"),
                glmDefaultClient, model -> "glm-5.3-flash".equals(model) ? glm53Client : glmDefaultClient));

        LlmProviderRegistry registry = LlmProviderRegistry.forTests(providers, "deepseek", true);
        ChatOrchestrator orchestrator = buildOrchestrator(base, registry);

        // 1. 默认走 DeepSeek
        ChatResponse r1 = orchestrator.chat(MEMBER, new ChatRequest("你好", "c-switch"));
        assertEquals("来自 DeepSeek 的问候", r1.reply());
        assertEquals("deepseek", r1.debug().get("providerUsed"));
        assertEquals("deepseek-flash", r1.debug().get("modelUsed"));

        // 2. 单请求指定 glm + glm-5.3-flash，不影响全局默认
        ChatResponse r2 = orchestrator.chat(MEMBER,
                new ChatRequest("你好", "c-switch", null, null, "glm", "glm-5.3-flash"));
        assertEquals("来自 GLM 5.3 的问候", r2.reply());
        assertEquals("glm", r2.debug().get("providerUsed"));
        assertEquals("glm-5.3-flash", r2.debug().get("modelUsed"));
        assertEquals("deepseek", registry.activeProviderId());

        // 3. 管理员热切换到 glm (glm-5.3-flash)，无需重启立即生效
        OpsAuthService opsAuth = mock(OpsAuthService.class);
        when(opsAuth.requireAdmin("Bearer adm")).thenReturn(new OpsAuthService.AdminPrincipal(1L, "admin"));
        OpsController ops = new OpsController(
                base.ops, opsAuth, base.transcripts, base.knowledge, base.properties, null,
                base.audits, null, registry);
        Result<Map<String, Object>> switched = ops.switchModel(
                "Bearer adm", new OpsController.ModelSwitchRequest("glm", "glm-5.3-flash"));
        assertEquals(0, switched.code());
        assertEquals("glm", switched.data().get("activeProvider"));

        ChatResponse r3 = orchestrator.chat(MEMBER, new ChatRequest("在吗", "c-switch"));
        assertEquals("来自 GLM 5.3 的问候", r3.reply());
        assertEquals("glm", r3.debug().get("providerUsed"));
        assertEquals("glm-5.3-flash", r3.debug().get("modelUsed"));

        // 4. 指定未配置渠道报 HTTP 400
        ApiException badProvider = assertThrows(ApiException.class, () ->
                orchestrator.chat(MEMBER, new ChatRequest("你好", "c-bad", null, null, "unknown", null)));
        assertEquals(400, badProvider.getHttpStatus());
    }

    @Test
    void automaticallyFailsOverPreStreamButRefusesMidStreamFailover() throws Exception {
        Harness base = new Harness(Props.llm(), new InMemoryConfirmStore(), new FakeStore(), null, new NgramEmbedder());
        MemberAssistantTools tools = new MemberAssistantTools(base.executor);
        AtomicInteger backupCalls = new AtomicInteger();

        ChatModel failingPrimaryModel = new ChatModel() {
            @Override
            public org.springframework.ai.chat.model.ChatResponse call(Prompt prompt) {
                throw new RuntimeException("429 余额不足或限流");
            }

            @Override
            public Flux<org.springframework.ai.chat.model.ChatResponse> stream(Prompt prompt) {
                return Flux.create(sink -> {
                    sink.next(new org.springframework.ai.chat.model.ChatResponse(
                            List.of(new Generation(new AssistantMessage("已经开始输出")))));
                    sink.error(new RuntimeException("连接中途断开"));
                });
            }
        };

        ChatModel healthyBackupModel = new ChatModel() {
            @Override
            public org.springframework.ai.chat.model.ChatResponse call(Prompt prompt) {
                backupCalls.incrementAndGet();
                return new org.springframework.ai.chat.model.ChatResponse(
                        List.of(new Generation(new AssistantMessage("备选 GLM 正常接管"))));
            }

            @Override
            public Flux<org.springframework.ai.chat.model.ChatResponse> stream(Prompt prompt) {
                backupCalls.incrementAndGet();
                return Flux.just(new org.springframework.ai.chat.model.ChatResponse(
                        List.of(new Generation(new AssistantMessage("备选 GLM 流式接管")))));
            }
        };

        Map<String, LlmProviderRegistry.TestProvider> providers = new LinkedHashMap<>();
        providers.put("deepseek", new LlmProviderRegistry.TestProvider(
                "DeepSeek", "deepseek-flash",
                ChatClient.builder(failingPrimaryModel).defaultSystem(SpringAiConfig.SYSTEM).defaultTools(tools).build()));
        providers.put("glm", new LlmProviderRegistry.TestProvider(
                "智谱 GLM", "glm-4.5-flash",
                ChatClient.builder(healthyBackupModel).defaultSystem(SpringAiConfig.SYSTEM).defaultTools(tools).build()));

        LlmProviderRegistry registry = LlmProviderRegistry.forTests(providers, "deepseek", true);
        ChatOrchestrator orchestrator = buildOrchestrator(base, registry);

        // 1. 吐字前主渠道报错 -> 自动切换到备选 glm 并带自己的模型名 glm-4.5-flash 成功完成
        ChatResponse recovered = orchestrator.chat(MEMBER, new ChatRequest("你好", "c-failover"));
        assertEquals("备选 GLM 正常接管", recovered.reply());
        assertEquals("glm", recovered.debug().get("providerUsed"));
        assertEquals("glm-4.5-flash", recovered.debug().get("modelUsed"));
        assertEquals("deepseek", recovered.debug().get("providerFailoverFrom"));
        assertEquals(1, backupCalls.get());

        // 2. 流式已经吐字后中途断开 -> 严禁静默切到备用渠道重新生成，直接报 502
        List<String> tokens = new ArrayList<>();
        ChatListener listener = new ChatListener() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public void progress(String text) {
            }

            @Override
            public void token(String text) {
                tokens.add(text);
            }

            @Override
            public void cancelled() {
            }
        };
        ApiException midStreamError = assertThrows(ApiException.class, () ->
                orchestrator.chat(MEMBER, new ChatRequest("你好", "c-midstream"), ChatRun.detached(), listener));
        assertEquals(502, midStreamError.getHttpStatus());
        assertEquals(List.of("已经开始输出"), tokens);
        assertEquals(1, backupCalls.get());
        assertNotNull(registry.publicCatalog().get("providers"));
    }

    @Test
    void deepSeekOpenAiApiInjectsThinkingDisabledForCallAndStreamOnlyForDeepSeek() throws Exception {
        List<String> capturedBodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedBodies.add(reqBody);
            byte[] resp;
            if (reqBody.contains("\"stream\":true")) {
                resp = ("data: {\"id\":\"1\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"你好\"},\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            } else {
                resp = """
                        {"id":"1","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"你好"},"finish_reason":"stop"}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
            }
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            ObjectMapper mapper = new ObjectMapper();
            OpenAiApi deepSeekApi = SpringAiConfig.buildOpenAiApi(
                    "deepseek", baseUrl, "sk-ds", "/v1/chat/completions", mapper);
            OpenAiChatModel dsModel = OpenAiChatModel.builder()
                    .openAiApi(deepSeekApi)
                    .defaultOptions(OpenAiChatOptions.builder().model("deepseek-flash").temperature(0.0).build())
                    .build();
            assertEquals("你好", dsModel.call("hi"));
            assertEquals("你好", dsModel.stream(new Prompt("hi")).map(r -> r.getResult().getOutput().getText()).collectList().block().get(0));

            OpenAiApi glmApi = SpringAiConfig.buildOpenAiApi(
                    "glm", baseUrl, "sk-glm", "/v1/chat/completions", mapper);
            OpenAiChatModel glmModel = OpenAiChatModel.builder()
                    .openAiApi(glmApi)
                    .defaultOptions(OpenAiChatOptions.builder().model("glm-4.5-flash").temperature(0.0).build())
                    .build();
            assertEquals("你好", glmModel.call("hi"));

            assertEquals(3, capturedBodies.size());
            assertTrue(capturedBodies.get(0).contains("\"thinking\":{\"type\":\"disabled\"}"));
            assertTrue(capturedBodies.get(1).contains("\"thinking\":{\"type\":\"disabled\"}"));
            assertFalse(capturedBodies.get(2).contains("\"thinking\""));
        } finally {
            server.stop(0);
        }
    }

    private static ChatOrchestrator buildOrchestrator(Harness base, LlmProviderRegistry registry) {
        IntentRouter router = new IntentRouter();
        RuleChatService rules = new RuleChatService(router, base.executor, base.session, base.properties);
        LlmToolLoop loop = LlmToolLoop.forMultiProviderTests(
                registry, base.executor, base.registry, router, base.mapper, base.session, base.properties);
        EntryOrderBinder entry = new EntryOrderBinder(base.fakeStore, base.session);
        return new ChatOrchestrator(rules, loop, base.properties, base.session, base.traces, base.writes, entry);
    }

    private static ChatModel fixedTextModel(String text) {
        return prompt -> new org.springframework.ai.chat.model.ChatResponse(
                List.of(new Generation(new AssistantMessage(text))));
    }
}
