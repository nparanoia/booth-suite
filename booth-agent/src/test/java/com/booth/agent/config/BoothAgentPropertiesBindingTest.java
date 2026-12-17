package com.booth.agent.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoothAgentPropertiesBindingTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(Config.class)
            .withPropertyValues(
                    "booth.gateway-base-url=http://localhost:8080",
                    "booth.agent.confirm-ttl=10m",
                    "booth.agent.knowledge-min-score=1",
                    "booth.agent.vector-min-score=0.72",
                    "booth.agent.max-tool-steps=4",
                    "booth.agent.timeout-retries=2",
                    "booth.agent.llm.enabled=true",
                    "booth.agent.llm.base-url=https://open.bigmodel.cn/api/paas/v4",
                    "booth.agent.llm.api-key=sk-llm",
                    "booth.agent.llm.model=glm-4-flash",
                    "booth.agent.embedding.provider=openai",
                    "booth.agent.embedding.model=embedding-3",
                    "booth.agent.embedding.dimensions=256",
                    "booth.agent.embedding.base-url=https://open.bigmodel.cn/api/paas/v4",
                    "booth.agent.embedding.api-key=sk-emb"
            );

    @Test
    void bindsNestedEmbeddingRecordWithExplicitCanonicalConstructor() {
        contextRunner.run(context -> {
            BoothAgentProperties props = context.getBean(BoothAgentProperties.class);
            assertEquals("openai", props.agent().embedding().provider());
            assertEquals("embedding-3", props.agent().embedding().model());
            assertEquals(256, props.agent().embedding().dimensions());
            assertEquals("https://open.bigmodel.cn/api/paas/v4", props.agent().embedding().baseUrl());
            assertEquals("sk-emb", props.agent().embedding().apiKey());
        });
    }

    @Test
    void bindsMultiProviderLlmAndDetectsModelEnabledWithoutLegacyKey() {
        new ApplicationContextRunner()
                .withUserConfiguration(Config.class)
                .withPropertyValues(
                        "booth.gateway-base-url=http://localhost:8080",
                        "booth.agent.confirm-ttl=10m",
                        "booth.agent.knowledge-min-score=1",
                        "booth.agent.vector-min-score=0.72",
                        "booth.agent.max-tool-steps=4",
                        "booth.agent.timeout-retries=2",
                        "booth.agent.llm.enabled=true",
                        "booth.agent.llm.base-url=https://api.openai.com",
                        "booth.agent.llm.api-key=sk-local-disabled",
                        "booth.agent.llm.model=gpt-4o-mini",
                        "booth.agent.llm.active-provider=deepseek",
                        "booth.agent.llm.providers.deepseek.label=DeepSeek",
                        "booth.agent.llm.providers.deepseek.base-url=https://api.deepseek.com",
                        "booth.agent.llm.providers.deepseek.api-key=sk-ds-test",
                        "booth.agent.llm.providers.deepseek.completions-path=/v1/chat/completions",
                        "booth.agent.llm.providers.deepseek.model=deepseek-flash",
                        "booth.agent.llm.providers.deepseek.models[0]=deepseek-flash",
                        "booth.agent.llm.providers.deepseek.models[1]=deepseek-v4-pro",
                        "booth.agent.llm.providers.glm.label=智谱 GLM",
                        "booth.agent.llm.providers.glm.base-url=https://open.bigmodel.cn/api/paas/v4",
                        "booth.agent.llm.providers.glm.api-key=sk-glm-test",
                        "booth.agent.llm.providers.glm.completions-path=/chat/completions",
                        "booth.agent.llm.providers.glm.model=glm-4.5-flash"
                )
                .run(context -> {
                    BoothAgentProperties props = context.getBean(BoothAgentProperties.class);
                    assertTrue(props.modelEnabled());
                    assertFalse(props.embeddingModelEnabled());
                    assertTrue(props.agent().llm().isFallbackEnabled());
                    assertEquals("deepseek", props.agent().llm().activeProvider());
                    assertEquals(2, props.agent().llm().providers().size());
                    assertTrue(props.agent().llm().providers().get("deepseek").configured());
                    assertTrue(props.agent().llm().providers().get("glm").configured());
                    assertEquals("/chat/completions", props.agent().llm().providers().get("glm").completionsPath());
                    assertEquals(java.util.List.of("deepseek-flash", "deepseek-v4-pro"),
                            props.agent().llm().providers().get("deepseek").models());
                });
    }

    @Configuration
    @EnableConfigurationProperties(BoothAgentProperties.class)
    static class Config {
    }
}
