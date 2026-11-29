package com.booth.agent.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

    @Configuration
    @EnableConfigurationProperties(BoothAgentProperties.class)
    static class Config {
    }
}
