package com.booth.agent;

import com.booth.agent.support.TestPg;
import com.booth.agent.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.data.redis.timeout=500ms",
        "spring.data.redis.connect-timeout=500ms",
        "booth.agent.embedding.provider=ngram",
        "booth.agent.stream.pubsub-cancel-enabled=false"
})
class ContextLoadsTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        TestPg.ensureStarted();
        registry.add("spring.datasource.url", TestPg::jdbcUrl);
        registry.add("spring.datasource.username", TestPg::username);
        registry.add("spring.datasource.password", TestPg::password);
    }

    @Autowired
    private ToolRegistry registry;

    @Test
    void registersExactlyTheAllowlist() {
        assertEquals(List.of(
                        "calculate",
                        "get_product_detail",
                        "list_orders",
                        "list_returns",
                        "prepare_cancel",
                        "prepare_change_address",
                        "prepare_return",
                        "query_order",
                        "search_policy",
                        "search_products",
                        "transfer_human"),
                registry.names());
    }
}
