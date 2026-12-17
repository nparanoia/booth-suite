package com.booth.gateway.filter;

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayParamFlowItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import com.alibaba.csp.sentinel.adapter.gateway.sc.callback.GatewayCallbackManager;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.util.Set;

@Configuration
public class SeckillGatewayLimitConfig {

    private static final String SECKILL_BODY = "{\"code\":30508,\"message\":\"抢购人数太多，请稍后再试\",\"success\":false}";
    private static final String LOGIN_BODY = "{\"code\":10006,\"message\":\"登录请求过于频繁，请稍后再试\",\"success\":false}";
    private static final PathPattern BUY = PathPatternParser.defaultInstance.parse("/trade/app/seckill/*/orders");
    private static final PathPattern MEMBER_LOGIN = PathPatternParser.defaultInstance.parse("/user/open/members/login");
    private static final PathPattern ADMIN_LOGIN = PathPatternParser.defaultInstance.parse("/user/open/admin-auth/login");

    private final Counter requests;
    private final Counter limited;
    private final Counter loginLimited;

    @Value("${booth.seckill.gateway-qps:25}")
    private double gatewayQps = 25;

    @Value("${booth.seckill.gateway-user-qps:5}")
    private double gatewayUserQps = 5;

    @Value("${booth.seckill.gateway-interval-sec:1}")
    private int intervalSec = 1;

    @Value("${booth.login.gateway-qps:10}")
    private double loginGatewayQps = 10;

    @Value("${booth.login.gateway-interval-sec:1}")
    private int loginIntervalSec = 1;

    public SeckillGatewayLimitConfig(MeterRegistry registry) {
        this.requests = Counter.builder("booth.seckill.requests")
                .description("经过网关的秒杀提交次数")
                .register(registry);
        this.limited = Counter.builder("booth.seckill.limited")
                .description("秒杀被限流的次数")
                .tag("source", "gateway")
                .register(registry);
        this.loginLimited = Counter.builder("booth.login.limited")
                .description("登录被网关限流的次数")
                .tag("source", "gateway")
                .register(registry);
    }

    @PostConstruct
    public void load() {
        GatewayFlowRule seckillRouteRule = new GatewayFlowRule("booth-trade-seckill-buy")
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_ROUTE_ID)
                .setCount(gatewayQps)
                .setIntervalSec(intervalSec);

        GatewayFlowRule seckillUserRule = new GatewayFlowRule("booth-trade-seckill-buy")
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_ROUTE_ID)
                .setCount(gatewayUserQps)
                .setIntervalSec(intervalSec)
                .setParamItem(new GatewayParamFlowItem()
                        .setParseStrategy(SentinelGatewayConstants.PARAM_PARSE_STRATEGY_HEADER)
                        .setFieldName(HttpHeaders.AUTHORIZATION));

        GatewayFlowRule loginIpRule = new GatewayFlowRule("booth-user-login")
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_ROUTE_ID)
                .setCount(loginGatewayQps)
                .setIntervalSec(loginIntervalSec)
                .setParamItem(new GatewayParamFlowItem()
                        .setParseStrategy(SentinelGatewayConstants.PARAM_PARSE_STRATEGY_CLIENT_IP));

        GatewayRuleManager.loadRules(Set.of(seckillRouteRule, seckillUserRule, loginIpRule));
        GatewayCallbackManager.setBlockHandler((exchange, ex) -> {
            if (isLogin(exchange)) {
                loginLimited.increment();
                return ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Mono.just(LOGIN_BODY), String.class);
            }
            if (isBuy(exchange)) {
                requests.increment();
                limited.increment();
            }
            return ServerResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Mono.just(SECKILL_BODY), String.class);
        });
    }

    /** 限流发生在更早的过滤器里，被拦住的请求不会走到这里，避免和拦截回调重复计数。 */
    @Bean
    public GlobalFilter seckillRequestCounter() {
        return new GlobalFilter() {
            @Override
            public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
                if (isBuy(exchange)) {
                    requests.increment();
                }
                return chain.filter(exchange);
            }
        };
    }

    private static boolean isBuy(ServerWebExchange exchange) {
        if (!HttpMethod.POST.equals(exchange.getRequest().getMethod())) {
            return false;
        }
        PathContainer path = exchange.getRequest().getPath().pathWithinApplication();
        return BUY.matches(path);
    }

    private static boolean isLogin(ServerWebExchange exchange) {
        if (!HttpMethod.POST.equals(exchange.getRequest().getMethod())) {
            return false;
        }
        PathContainer path = exchange.getRequest().getPath().pathWithinApplication();
        return MEMBER_LOGIN.matches(path) || ADMIN_LOGIN.matches(path);
    }
}
