package com.booth.common.web.security;

import com.booth.common.core.constant.AuthHeaders;
import com.booth.common.core.exception.CommonErrorCode;
import com.booth.common.core.security.InMemoryNonceStore;
import com.booth.common.core.security.NonceStore;
import com.booth.common.core.security.RequestSigner;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 下游服务的身份校验，不依赖“请求一定经过网关”：
 * <ul>
 *     <li>带身份头的请求必须有网关签名且绑定请求方法/路径与一次性 Nonce，否则视为伪造或重放</li>
 *     <li>/app/** 要求已验证的会员身份，/admin/** 要求已验证的管理员身份</li>
 *     <li>/inner/** 要求服务间调用签名，同时绑定方法、路径、请求体 SHA-256 与一次性 Nonce</li>
 * </ul>
 * 路径用 PathPattern 匹配（会先解码再比较），与 Spring MVC 的路由口径一致，避免 /%61pp/... 这类编码路径绕过。
 */
@RequiredArgsConstructor
public class IdentityFilter extends OncePerRequestFilter {

    /** 当前管理员权限码集合，供 {@link PermissionInterceptor} 读取 */
    public static final String ADMIN_PERMS_ATTR = IdentityFilter.class.getName() + ".ADMIN_PERMS";

    private static final int MAX_INNER_BODY_BYTES = 2 * 1024 * 1024;
    private static final Duration NONCE_TTL = Duration.ofSeconds(RequestSigner.MAX_SKEW_SECONDS * 2);

    private static final PathPattern APP = PathPatternParser.defaultInstance.parse("/app/**");
    private static final PathPattern ADMIN = PathPatternParser.defaultInstance.parse("/admin/**");
    private static final PathPattern INNER = PathPatternParser.defaultInstance.parse("/inner/**");

    private final RequestSigner signer;
    private final JsonErrorWriter errorWriter;
    private final NonceStore nonceStore;

    public IdentityFilter(RequestSigner signer, JsonErrorWriter errorWriter) {
        this(signer, errorWriter, new InMemoryNonceStore());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        PathContainer path = RequestPath.parse(request.getRequestURI(), request.getContextPath()).pathWithinApplication();
        String decodedPath = decodedPath(path);
        long now = System.currentTimeMillis() / 1000;

        if (INNER.matches(path)) {
            CachedBodyHttpServletRequest cached;
            try {
                cached = new CachedBodyHttpServletRequest(request, MAX_INNER_BODY_BYTES);
            } catch (BodyTooLargeException e) {
                errorWriter.write(response, HttpStatus.PAYLOAD_TOO_LARGE.value(), CommonErrorCode.PARAM_INVALID, "请求体过大");
                return;
            }
            if (!verifyInner(cached, decodedPath, now)) {
                errorWriter.write(response, HttpStatus.FORBIDDEN.value(), CommonErrorCode.FORBIDDEN, "仅限服务间调用");
                return;
            }
            chain.doFilter(cached, response);
            return;
        }

        String memberId = request.getHeader(AuthHeaders.MEMBER_ID);
        String adminId = request.getHeader(AuthHeaders.ADMIN_ID);
        String perms = request.getHeader(AuthHeaders.ADMIN_PERMS);
        boolean hasIdentity = memberId != null || adminId != null || perms != null;

        if (hasIdentity && !verifyIdentity(request, memberId, adminId, perms, decodedPath, now)) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED.value(), CommonErrorCode.UNAUTHORIZED, "身份签名无效");
            return;
        }
        if (APP.matches(path) && memberId == null) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED.value(), CommonErrorCode.UNAUTHORIZED, null);
            return;
        }
        if (ADMIN.matches(path) && adminId == null) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED.value(), CommonErrorCode.UNAUTHORIZED, null);
            return;
        }
        if (adminId != null) {
            request.setAttribute(ADMIN_PERMS_ATTR, parsePerms(perms));
        }
        chain.doFilter(request, response);
    }

    private boolean verifyIdentity(HttpServletRequest request, String memberId, String adminId, String perms,
                                   String decodedPath, long now) {
        Long ts = parseLong(request.getHeader(AuthHeaders.AUTH_TIME));
        String nonce = request.getHeader(AuthHeaders.AUTH_NONCE);
        if (ts == null || !RequestSigner.withinSkew(ts, now) || !validNonce(nonce)) {
            return false;
        }
        String expected = signer.signIdentity(memberId, adminId, perms, request.getMethod(), decodedPath, ts, nonce);
        if (!RequestSigner.matches(expected, request.getHeader(AuthHeaders.AUTH_SIGN))) {
            return false;
        }
        return nonceStore.markIfAbsent("id:" + nonce, NONCE_TTL);
    }

    private boolean verifyInner(CachedBodyHttpServletRequest request, String decodedPath, long now) {
        Long ts = parseLong(request.getHeader(AuthHeaders.INNER_TIME));
        String nonce = request.getHeader(AuthHeaders.INNER_NONCE);
        if (ts == null || !RequestSigner.withinSkew(ts, now) || !validNonce(nonce)) {
            return false;
        }
        String bodyHash = RequestSigner.sha256Hex(request.getCachedBody());
        String expected = signer.signInner(request.getMethod(), decodedPath, bodyHash, ts, nonce);
        if (!RequestSigner.matches(expected, request.getHeader(AuthHeaders.INNER_SIGN))) {
            return false;
        }
        return nonceStore.markIfAbsent("inner:" + nonce, NONCE_TTL);
    }

    private static boolean validNonce(String nonce) {
        return nonce != null && nonce.length() >= 16 && nonce.length() <= 64 && !nonce.isBlank();
    }

    private static String decodedPath(PathContainer path) {
        StringBuilder sb = new StringBuilder();
        for (PathContainer.Element element : path.elements()) {
            if (element instanceof PathContainer.PathSegment seg) {
                sb.append('/').append(seg.valueToMatch());
            }
        }
        return RequestSigner.normalizePath(sb.toString());
    }

    private static Set<String> parsePerms(String perms) {
        if (perms == null || perms.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(perms.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    private static Long parseLong(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static final class BodyTooLargeException extends RuntimeException {
    }

    private static final class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

        private final byte[] cachedBody;

        CachedBodyHttpServletRequest(HttpServletRequest request, int maxBytes) throws IOException {
            super(request);
            this.cachedBody = readBounded(request.getInputStream(), maxBytes);
        }

        byte[] getCachedBody() {
            return cachedBody;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bais = new ByteArrayInputStream(cachedBody);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return bais.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                }

                @Override
                public int read() {
                    return bais.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return bais.read(b, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null || encoding.isBlank()
                    ? StandardCharsets.UTF_8 : Charset.forName(encoding);
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }

        private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new BodyTooLargeException();
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
}
