package com.booth.common.core.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;

/**
 * 网关与服务、服务与服务之间共享同一个密钥，用 HMAC-SHA256 对身份头及请求要素签名。
 * 签名绑定方法、路径、请求体摘要、时间戳与 Nonce，配合 {@link NonceStore} 防篡改与重放。
 */
public final class RequestSigner {

    public static final long MAX_SKEW_SECONDS = 300;
    public static final String DEV_SECRET = "dev-only-secret-change-me-0123456789abcdef";
    private static final String ALGORITHM = "HmacSHA256";
    private static final int MIN_SECRET_LENGTH = 32;
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final SecretKeySpec key;

    public RequestSigner(String secret) {
        if (secret == null || secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException("booth.security.secret 至少 " + MIN_SECRET_LENGTH + " 个字符");
        }
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    public static void assertSecretSafe(String secret, boolean allowDevSecret) {
        if (secret == null || secret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException("booth.security.secret 至少 " + MIN_SECRET_LENGTH + " 个字符");
        }
        if (DEV_SECRET.equals(secret) && !allowDevSecret) {
            throw new IllegalStateException(
                    "正在使用仓库默认签名密钥。生产环境必须设置强随机 BOOTH_SECURITY_SECRET；仅本机开发可显式设置 BOOTH_SECURITY_ALLOW_DEV_SECRET=true");
        }
    }

    public String signIdentity(String memberId, String adminId, String perms,
                               String method, String path, long epochSeconds, String nonce) {
        return hmac("identity|" + nullToEmpty(memberId) + "|" + nullToEmpty(adminId) + "|"
                + nullToEmpty(perms) + "|" + upper(method) + "|" + normalizePath(path) + "|"
                + epochSeconds + "|" + nullToEmpty(nonce));
    }

    public String signInner(String method, String path, String bodySha256, long epochSeconds, String nonce) {
        return hmac("inner|" + upper(method) + "|" + normalizePath(path) + "|"
                + nullToEmpty(bodySha256) + "|" + epochSeconds + "|" + nullToEmpty(nonce));
    }

    /**
     * 对调用方拼好的原文签名。模拟支付回调用它，和生产环境的验签走同一套算法。
     */
    public String signContent(String content) {
        return hmac(content);
    }

    public static String randomNonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String sha256Hex(byte[] body) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(body == null ? new byte[0] : body);
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String normalizePath(String path) {
        if (path == null || path.isBlank()) {
            return "/";
        }
        int q = path.indexOf('?');
        String clean = q >= 0 ? path.substring(0, q) : path;
        StringBuilder sb = new StringBuilder(clean.length() + 1);
        boolean prevSlash = false;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (c == '/') {
                if (!prevSlash) {
                    sb.append('/');
                    prevSlash = true;
                }
            } else {
                if (sb.isEmpty()) {
                    sb.append('/');
                }
                sb.append(c);
                prevSlash = false;
            }
        }
        if (sb.isEmpty()) {
            return "/";
        }
        if (sb.length() > 1 && sb.charAt(sb.length() - 1) == '/') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString();
    }

    /**
     * 常量时间比较，避免通过响应耗时逐字节猜出签名。
     */
    public static boolean matches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    public static boolean withinSkew(long epochSeconds, long nowEpochSeconds) {
        return Math.abs(nowEpochSeconds - epochSeconds) <= MAX_SKEW_SECONDS;
    }

    private String hmac(String content) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(content.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String upper(String method) {
        return method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
