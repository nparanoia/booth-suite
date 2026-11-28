package com.booth.agent.knowledge;

import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.support.Props;
import com.booth.agent.support.TestPg;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeServiceTest {

    private AtomicInteger embedCalls;
    private KnowledgeService knowledge;

    @BeforeEach
    void setUp() throws Exception {
        TestPg.ensureStarted();
        DriverManagerDataSource ds = new DriverManagerDataSource(
                TestPg.jdbcUrl(), TestPg.username(), TestPg.password());
        embedCalls = new AtomicInteger();
        NgramEmbedder delegate = new NgramEmbedder();
        TextEmbedder counting = new TextEmbedder() {
            @Override
            public float[] embed(String text) {
                embedCalls.incrementAndGet();
                return delegate.embed(text);
            }

            @Override
            public String name() {
                return "counting-ngram";
            }
        };
        BoothAgentProperties props = Props.rules();
        knowledge = new KnowledgeService(props, ds, counting);
        knowledge.load();
        embedCalls.set(0);
    }

    @Test
    void retrieveEmbedsQueryStrictlyOnceAndNeverReEmbedsChunks() {
        KnowledgeService.RetrievalResult result = knowledge.retrieve("退货政策里的运费险怎么赔");
        assertTrue(result.hit());
        assertEquals("freight-insurance.md", result.source());
        assertEquals(1, embedCalls.get());
    }

    @Test
    void newShippingAndOrderCouponDocsHitWhileUnsupportedTopicsRefuse() {
        KnowledgeService.RetrievalResult addr = knowledge.retrieve("待发货订单能改地址吗");
        assertTrue(addr.hit());
        assertEquals("shipping-and-address.md", addr.source());

        KnowledgeService.RetrievalResult coupon = knowledge.retrieve("订单超时关闭后优惠券会退吗");
        assertTrue(coupon.hit());
        assertEquals("order-and-coupon.md", coupon.source());

        assertFalse(knowledge.retrieve("退货政策里的海外仓怎么退").hit());
        assertFalse(knowledge.retrieve("怎么退").hit());
    }
}
