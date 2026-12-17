package com.booth.api.config;

import com.booth.api.product.StockInnerClient;
import com.booth.common.core.constant.AuthHeaders;
import com.booth.common.core.security.RequestSigner;
import feign.Request;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Target;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InnerAuthAutoConfigurationTest {

    private static final String SECRET = "test-feign-inner-auth-secret-0123456789";

    @Test
    void rejectsDevSecretUnlessAllowed() {
        InnerAuthAutoConfiguration cfg = new InnerAuthAutoConfiguration();
        assertThrows(IllegalStateException.class, () -> cfg.innerAuthRequestInterceptor(RequestSigner.DEV_SECRET, false));
        assertNotNull(cfg.innerAuthRequestInterceptor(RequestSigner.DEV_SECRET, true));
    }

    @Test
    void signsFullPathMethodBodyHashAndNonceForBoothApiTarget() {
        RequestInterceptor interceptor = new InnerAuthAutoConfiguration().innerAuthRequestInterceptor(SECRET, false);
        RequestTemplate template = new RequestTemplate();
        template.feignTarget(new Target.HardCodedTarget<>(StockInnerClient.class, "booth-product", "http://booth-product/inner/stock"));
        template.method(Request.HttpMethod.POST);
        template.uri("/lock");
        byte[] body = "{\"orderSn\":\"ORD-1\"}".getBytes(StandardCharsets.UTF_8);
        template.body(body, StandardCharsets.UTF_8);

        interceptor.apply(template);

        String time = template.headers().get(AuthHeaders.INNER_TIME).iterator().next();
        String nonce = template.headers().get(AuthHeaders.INNER_NONCE).iterator().next();
        String sign = template.headers().get(AuthHeaders.INNER_SIGN).iterator().next();
        RequestSigner verifier = new RequestSigner(SECRET);
        String expected = verifier.signInner("POST", "/inner/stock/lock",
                RequestSigner.sha256Hex(body), Long.parseLong(time), nonce);
        assertTrue(RequestSigner.matches(expected, sign));
    }

    @Test
    void skipsNonBoothApiTarget() {
        RequestInterceptor interceptor = new InnerAuthAutoConfiguration().innerAuthRequestInterceptor(SECRET, false);
        RequestTemplate template = new RequestTemplate();
        template.feignTarget(new Target.HardCodedTarget<>(Runnable.class, "ext", "https://api.example.com"));
        template.method(Request.HttpMethod.GET);
        template.uri("/ping");

        interceptor.apply(template);

        assertFalse(template.headers().containsKey(AuthHeaders.INNER_SIGN));
        assertEquals("/ping", template.path());
    }
}
