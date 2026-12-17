package com.booth.common.core.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequestSignerTest {

    private static final String STRONG_SECRET = "strong-test-secret-key-0123456789abcdef";

    @Test
    void assertSecretSafeRejectsDevSecretUnlessExplicitlyAllowed() {
        assertThrows(IllegalStateException.class, () -> RequestSigner.assertSecretSafe(RequestSigner.DEV_SECRET, false));
        assertThrows(IllegalStateException.class, () -> RequestSigner.assertSecretSafe("short", true));

        RequestSigner.assertSecretSafe(RequestSigner.DEV_SECRET, true);
        RequestSigner.assertSecretSafe(STRONG_SECRET, false);
    }

    @Test
    void signInnerBindsMethodPathBodyHashTimestampAndNonce() {
        RequestSigner signer = new RequestSigner(STRONG_SECRET);
        String bodyHash = RequestSigner.sha256Hex("{\"orderSn\":\"ORD-1\"}".getBytes(StandardCharsets.UTF_8));
        String base = signer.signInner("POST", "/inner/stock/lock", bodyHash, 1700000000L, "nonce-1234567890123456");

        assertTrue(RequestSigner.matches(base,
                signer.signInner("post", "/inner//stock/lock/", bodyHash, 1700000000L, "nonce-1234567890123456")));
        assertNotEquals(base, signer.signInner("GET", "/inner/stock/lock", bodyHash, 1700000000L, "nonce-1234567890123456"));
        assertNotEquals(base, signer.signInner("POST", "/inner/stock/release", bodyHash, 1700000000L, "nonce-1234567890123456"));
        assertNotEquals(base, signer.signInner("POST", "/inner/stock/lock", RequestSigner.sha256Hex("tampered".getBytes(StandardCharsets.UTF_8)), 1700000000L, "nonce-1234567890123456"));
        assertNotEquals(base, signer.signInner("POST", "/inner/stock/lock", bodyHash, 1700000001L, "nonce-1234567890123456"));
        assertNotEquals(base, signer.signInner("POST", "/inner/stock/lock", bodyHash, 1700000000L, "nonce-other-1234567890"));
    }

    @Test
    void signIdentityBindsIdentityMethodPathAndNonce() {
        RequestSigner signer = new RequestSigner(STRONG_SECRET);
        String sig = signer.signIdentity("10", null, null, "POST", "/app/orders", 1700000000L, "nonce-1234567890123456");

        assertNotEquals(sig, signer.signIdentity("11", null, null, "POST", "/app/orders", 1700000000L, "nonce-1234567890123456"));
        assertNotEquals(sig, signer.signIdentity("10", null, null, "DELETE", "/app/orders", 1700000000L, "nonce-1234567890123456"));
        assertNotEquals(sig, signer.signIdentity("10", null, null, "POST", "/app/orders/cancel", 1700000000L, "nonce-1234567890123456"));
        assertNotEquals(sig, signer.signIdentity("10", null, null, "POST", "/app/orders", 1700000000L, "nonce-other-1234567890"));
    }

    @Test
    void normalizePathAndWithinSkewBehaveAsExpected() {
        assertEquals("/", RequestSigner.normalizePath(null));
        assertEquals("/inner/stock/lock", RequestSigner.normalizePath("//inner//stock/lock/?a=1"));
        assertTrue(RequestSigner.withinSkew(1000L, 1000L + RequestSigner.MAX_SKEW_SECONDS));
        assertFalse(RequestSigner.withinSkew(1000L, 1000L + RequestSigner.MAX_SKEW_SECONDS + 1));
    }
}
