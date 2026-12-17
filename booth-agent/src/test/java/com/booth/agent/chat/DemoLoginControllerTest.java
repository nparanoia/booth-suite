package com.booth.agent.chat;

import com.booth.agent.common.ApiException;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.support.Props;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class DemoLoginControllerTest {

    @Test
    void disabledByDefaultAndMountedWhenPropertyTrue() {
        new ApplicationContextRunner()
                .withUserConfiguration(DemoBaseConfig.class, DemoLoginController.class)
                .withPropertyValues(
                        "booth.gateway-base-url=http://gateway.test",
                        "booth.agent.confirm-ttl=10m",
                        "booth.agent.knowledge-min-score=1",
                        "booth.agent.vector-min-score=0.72",
                        "booth.agent.max-tool-steps=4",
                        "booth.agent.timeout-retries=2",
                        "booth.agent.llm.enabled=false",
                        "booth.agent.embedding.provider=ngram",
                        "booth.agent.embedding.model=ngram",
                        "booth.agent.embedding.dimensions=256")
                .run(ctx -> assertEquals(0, ctx.getBeansOfType(DemoLoginController.class).size()));

        new ApplicationContextRunner()
                .withUserConfiguration(DemoBaseConfig.class, DemoLoginController.class)
                .withPropertyValues(
                        "booth.gateway-base-url=http://gateway.test",
                        "booth.agent.confirm-ttl=10m",
                        "booth.agent.knowledge-min-score=1",
                        "booth.agent.vector-min-score=0.72",
                        "booth.agent.max-tool-steps=4",
                        "booth.agent.timeout-retries=2",
                        "booth.agent.llm.enabled=false",
                        "booth.agent.embedding.provider=ngram",
                        "booth.agent.embedding.model=ngram",
                        "booth.agent.embedding.dimensions=256",
                        "booth.agent.demo-login-enabled=true")
                .run(ctx -> assertEquals(1, ctx.getBeansOfType(DemoLoginController.class).size()));
    }

    @Test
    void ignoresSpoofedForwardedForWhenUntrustedAndEnforcesRateLimitAndBoundedMap() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        for (int i = 0; i < 20; i++) {
            server.expect(requestTo("http://gateway.test/user/open/members/login"))
                    .andRespond(withSuccess("{\"code\":40100,\"message\":\"密码错误\",\"data\":null}",
                            MediaType.APPLICATION_JSON));
        }
        BoothAgentProperties props = new BoothAgentProperties("http://gateway.test", Props.rules().agent());
        DemoLoginController controller = new DemoLoginController(builder, props, 0);

        for (int i = 0; i < 20; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest();
            req.setRemoteAddr("10.0.0.5");
            // 企图通过伪造不同 X-Forwarded-For 绕过限流
            req.addHeader("X-Forwarded-For", "198.51.100." + i);
            assertThrows(ApiException.class, () ->
                    controller.login(new DemoLoginController.DemoLoginRequest("user", "wrong"), req));
        }

        MockHttpServletRequest blockedReq = new MockHttpServletRequest();
        blockedReq.setRemoteAddr("10.0.0.5");
        blockedReq.addHeader("X-Forwarded-For", "203.0.113.99");
        ApiException limited = assertThrows(ApiException.class, () ->
                controller.login(new DemoLoginController.DemoLoginRequest("user", "wrong"), blockedReq));
        assertEquals(429, limited.getHttpStatus());
        assertEquals(1, controller.trackedIpCount());
        server.verify();
    }

    @Configuration
    @EnableConfigurationProperties(BoothAgentProperties.class)
    static class DemoBaseConfig {
        @Bean
        RestClient.Builder restClientBuilder() {
            return RestClient.builder();
        }
    }
}
