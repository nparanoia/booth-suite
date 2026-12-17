package com.booth.gateway.filter;

import com.booth.common.core.constant.AuthHeaders;
import com.booth.common.core.security.RequestSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthFilterTest {

    private static final String SECRET = "test-gateway-auth-filter-secret-012345";

    @Test
    void rejectsDefaultDevSecretUnlessAllowed() {
        GatewayResponses responses = new GatewayResponses(new ObjectMapper());
        assertThrows(IllegalStateException.class, () -> new AuthFilter(
                RequestSigner.DEV_SECRET, false, 0, responses, (t, a) -> AuthFilter.Identity.ANONYMOUS));
    }

    @Test
    void stripsForgedHeadersResolvesTrustedIpAndSignsDownstreamPath() {
        GatewayResponses responses = new GatewayResponses(new ObjectMapper());
        AuthFilter filter = new AuthFilter(SECRET, false, 1, responses,
                (token, adminPath) -> new AuthFilter.Identity("99", null, null));

        MockServerHttpRequest request = MockServerHttpRequest
                .post("/trade/app/seckill/1/orders")
                .remoteAddress(new InetSocketAddress("10.0.0.2", 12345))
                .header(HttpHeaders.AUTHORIZATION, "Bearer tok-1")
                .header("X-Forwarded-For", "1.2.3.4, 203.0.113.9")
                .header(AuthHeaders.MEMBER_ID, "1")
                .header(AuthHeaders.CLIENT_IP, "9.9.9.9")
                .header(AuthHeaders.INNER_SIGN, "forged")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        GatewayFilterChain chain = ex -> {
            forwarded.set(ex);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        HttpHeaders out = forwarded.get().getRequest().getHeaders();
        assertEquals("99", out.getFirst(AuthHeaders.MEMBER_ID));
        assertEquals("203.0.113.9", out.getFirst(AuthHeaders.CLIENT_IP));
        assertNull(out.getFirst(AuthHeaders.INNER_SIGN));

        String ts = out.getFirst(AuthHeaders.AUTH_TIME);
        String nonce = out.getFirst(AuthHeaders.AUTH_NONCE);
        String sign = out.getFirst(AuthHeaders.AUTH_SIGN);
        assertNotNull(ts);
        assertNotNull(nonce);

        RequestSigner verifier = new RequestSigner(SECRET);
        String expected = verifier.signIdentity("99", null, null, "POST", "/app/seckill/1/orders",
                Long.parseLong(ts), nonce);
        assertTrue(RequestSigner.matches(expected, sign));
    }

    @Test
    void ignoresForwardedForWhenTrustedProxyHopsIsZero() {
        GatewayResponses responses = new GatewayResponses(new ObjectMapper());
        AuthFilter filter = new AuthFilter(SECRET, false, 0, responses,
                (token, adminPath) -> AuthFilter.Identity.ANONYMOUS);

        MockServerHttpRequest request = MockServerHttpRequest
                .post("/user/open/members/login")
                .remoteAddress(new InetSocketAddress("198.51.100.5", 4567))
                .header("X-Forwarded-For", "8.8.8.8")
                .build();
        MockServerWebExchange exchange = MockServerWebExchange.from(request);

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        filter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertEquals("198.51.100.5", forwarded.get().getRequest().getHeaders().getFirst(AuthHeaders.CLIENT_IP));
    }
}
