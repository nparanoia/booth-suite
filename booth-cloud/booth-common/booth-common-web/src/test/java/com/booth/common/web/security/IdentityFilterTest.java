package com.booth.common.web.security;

import com.booth.common.core.constant.AuthHeaders;
import com.booth.common.core.security.InMemoryNonceStore;
import com.booth.common.core.security.RequestSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IdentityFilterTest {

    private static final String SECRET = "test-identity-filter-secret-0123456789";

    private RequestSigner signer;
    private IdentityFilter filter;

    @BeforeEach
    void setUp() {
        signer = new RequestSigner(SECRET);
        filter = new IdentityFilter(signer, new JsonErrorWriter(new ObjectMapper()), new InMemoryNonceStore());
    }

    @Test
    void innerRequestVerifiesBodyHashPathMethodAndBlocksReplay() throws Exception {
        byte[] payload = "{\"orderSn\":\"ORD-1\"}".getBytes(StandardCharsets.UTF_8);
        long now = System.currentTimeMillis() / 1000;
        String nonce = RequestSigner.randomNonce();
        String sig = signer.signInner("POST", "/inner/stock/lock", RequestSigner.sha256Hex(payload), now, nonce);

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/inner/stock/lock");
        req.setContent(payload);
        req.addHeader(AuthHeaders.INNER_TIME, String.valueOf(now));
        req.addHeader(AuthHeaders.INNER_NONCE, nonce);
        req.addHeader(AuthHeaders.INNER_SIGN, sig);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        AtomicReference<String> downstreamBody = new AtomicReference<>();
        filter.doFilter(req, resp, (request, response) ->
                downstreamBody.set(new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8)));

        assertEquals(200, resp.getStatus());
        assertEquals("{\"orderSn\":\"ORD-1\"}", downstreamBody.get());

        // 原样重放同一 Nonce 必须被拒绝
        MockHttpServletRequest replay = new MockHttpServletRequest("POST", "/inner/stock/lock");
        replay.setContent(payload);
        replay.addHeader(AuthHeaders.INNER_TIME, String.valueOf(now));
        replay.addHeader(AuthHeaders.INNER_NONCE, nonce);
        replay.addHeader(AuthHeaders.INNER_SIGN, sig);
        MockHttpServletResponse replayResp = new MockHttpServletResponse();
        filter.doFilter(replay, replayResp, new MockFilterChain());
        assertEquals(403, replayResp.getStatus());
    }

    @Test
    void innerSignatureRejectsTamperedBodyOrPath() throws Exception {
        byte[] payload = "{\"amount\":10}".getBytes(StandardCharsets.UTF_8);
        long now = System.currentTimeMillis() / 1000;
        String nonce = RequestSigner.randomNonce();
        String sig = signer.signInner("POST", "/inner/members/1/integration/deduct",
                RequestSigner.sha256Hex(payload), now, nonce);

        // 篡改请求体
        MockHttpServletRequest tamperedBody = new MockHttpServletRequest("POST", "/inner/members/1/integration/deduct");
        tamperedBody.setContent("{\"amount\":9999}".getBytes(StandardCharsets.UTF_8));
        tamperedBody.addHeader(AuthHeaders.INNER_TIME, String.valueOf(now));
        tamperedBody.addHeader(AuthHeaders.INNER_NONCE, nonce);
        tamperedBody.addHeader(AuthHeaders.INNER_SIGN, sig);
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        filter.doFilter(tamperedBody, resp1, new MockFilterChain());
        assertEquals(403, resp1.getStatus());

        // 篡改目标接口路径
        MockHttpServletRequest tamperedPath = new MockHttpServletRequest("POST", "/inner/members/1/integration/reward");
        tamperedPath.setContent(payload);
        tamperedPath.addHeader(AuthHeaders.INNER_TIME, String.valueOf(now));
        tamperedPath.addHeader(AuthHeaders.INNER_NONCE, nonce);
        tamperedPath.addHeader(AuthHeaders.INNER_SIGN, sig);
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        filter.doFilter(tamperedPath, resp2, new MockFilterChain());
        assertEquals(403, resp2.getStatus());
    }

    @Test
    void appIdentityVerifiesBindingAndBlocksReplayAndForgedHeaders() throws Exception {
        long now = System.currentTimeMillis() / 1000;
        String nonce = RequestSigner.randomNonce();
        String sig = signer.signIdentity("42", null, null, "POST", "/app/orders", now, nonce);

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/app/orders");
        req.addHeader(AuthHeaders.MEMBER_ID, "42");
        req.addHeader(AuthHeaders.AUTH_TIME, String.valueOf(now));
        req.addHeader(AuthHeaders.AUTH_NONCE, nonce);
        req.addHeader(AuthHeaders.AUTH_SIGN, sig);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        filter.doFilter(req, resp, new MockFilterChain());
        assertEquals(200, resp.getStatus());

        // 重放同一 Nonce 被 401 拦截
        MockHttpServletRequest replay = new MockHttpServletRequest("POST", "/app/orders");
        replay.addHeader(AuthHeaders.MEMBER_ID, "42");
        replay.addHeader(AuthHeaders.AUTH_TIME, String.valueOf(now));
        replay.addHeader(AuthHeaders.AUTH_NONCE, nonce);
        replay.addHeader(AuthHeaders.AUTH_SIGN, sig);
        MockHttpServletResponse replayResp = new MockHttpServletResponse();
        filter.doFilter(replay, replayResp, new MockFilterChain());
        assertEquals(401, replayResp.getStatus());

        // 伪造身份头无有效签名被 401 拦截
        MockHttpServletRequest forged = new MockHttpServletRequest("GET", "/app/orders");
        forged.addHeader(AuthHeaders.MEMBER_ID, "42");
        MockHttpServletResponse forgedResp = new MockHttpServletResponse();
        filter.doFilter(forged, forgedResp, new MockFilterChain());
        assertEquals(401, forgedResp.getStatus());
    }
}
