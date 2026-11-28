package com.booth.gateway.filter;

import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SeckillGatewayLimitConfigTest {

    @Test
    void loadsConfiguredGatewayQpsAndInterval() {
        SeckillGatewayLimitConfig config = new SeckillGatewayLimitConfig(new SimpleMeterRegistry());
        ReflectionTestUtils.setField(config, "gatewayQps", 60.0);
        ReflectionTestUtils.setField(config, "intervalSec", 2);

        config.load();

        Set<GatewayFlowRule> rules = GatewayRuleManager.getRules();
        GatewayFlowRule rule = rules.stream()
                .filter(r -> "booth-trade-seckill-buy".equals(r.getResource()))
                .findFirst()
                .orElseThrow();
        assertEquals(60.0, rule.getCount());
        assertEquals(2, rule.getIntervalSec());
    }
}
