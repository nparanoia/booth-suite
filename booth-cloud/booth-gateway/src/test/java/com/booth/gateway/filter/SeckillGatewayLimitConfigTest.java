package com.booth.gateway.filter;

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SeckillGatewayLimitConfigTest {

    @Test
    void loadsSeckillRoutePerUserAndLoginPerIpRules() {
        SeckillGatewayLimitConfig config = new SeckillGatewayLimitConfig(new SimpleMeterRegistry());
        ReflectionTestUtils.setField(config, "gatewayQps", 60.0);
        ReflectionTestUtils.setField(config, "gatewayUserQps", 5.0);
        ReflectionTestUtils.setField(config, "intervalSec", 2);
        ReflectionTestUtils.setField(config, "loginGatewayQps", 12.0);
        ReflectionTestUtils.setField(config, "loginIntervalSec", 1);

        config.load();

        Set<GatewayFlowRule> rules = GatewayRuleManager.getRules();
        List<GatewayFlowRule> seckillRules = rules.stream()
                .filter(r -> "booth-trade-seckill-buy".equals(r.getResource()))
                .toList();
        assertEquals(2, seckillRules.size());
        assertTrue(seckillRules.stream().anyMatch(r -> r.getParamItem() == null && r.getCount() == 60.0 && r.getIntervalSec() == 2));
        assertTrue(seckillRules.stream().anyMatch(r -> r.getParamItem() != null
                && r.getParamItem().getParseStrategy() == SentinelGatewayConstants.PARAM_PARSE_STRATEGY_HEADER
                && HttpHeaders.AUTHORIZATION.equals(r.getParamItem().getFieldName())
                && r.getCount() == 5.0));

        GatewayFlowRule loginRule = rules.stream()
                .filter(r -> "booth-user-login".equals(r.getResource()))
                .findFirst()
                .orElseThrow();
        assertEquals(12.0, loginRule.getCount());
        assertEquals(SentinelGatewayConstants.PARAM_PARSE_STRATEGY_CLIENT_IP, loginRule.getParamItem().getParseStrategy());
    }
}
