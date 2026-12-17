package com.booth.gateway.filter;

import com.booth.common.core.constant.AuthHeaders;
import com.booth.common.core.exception.CommonErrorCode;
import com.booth.common.core.result.Result;
import com.booth.common.core.security.RequestSigner;
import com.booth.common.satoken.AdminPermsCache;
import com.booth.common.satoken.StpKit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.net.InetSocketAddress;

/**
 * 统一鉴权：
 * <ol>
 *     <li>删除客户端自带的全部身份头，防止伪造；按受信任代理跳数写入 X-Client-Ip</li>
 *     <li>/{服务}/admin/** 用管理员体系校验 Token，并从 Redis 读取权限码；其余路径按会员体系解析（/app/** 必须登录）</li>
 *     <li>把身份连同方法、剥离前缀后的下游路径、时间戳与随机 Nonce 签名，下游服务验签并防重放</li>
 * </ol>
 * Sa-Token 查询 Redis 是阻塞调用，放到 boundedElastic 线程池执行，不占用 Netty 事件循环线程。
 */
@Component
public class AuthFilter implements GlobalFilter, Ordered {

    private static final PathPattern APP = PathPatternParser.defaultInstance.parse("/*/app/**");
    private static final PathPattern ADMIN = PathPatternParser.defaultInstance.parse("/*/admin/**");

    private final RequestSigner signer;
    private final int trustedProxyHops;
    private final GatewayResponses responses;
    private final IdentityResolver identityResolver;

    @Autowired
    public AuthFilter(@Value("${booth.security.secret}") String secret,
                      @Value("${booth.security.allow-dev-secret:false}") boolean allowDevSecret,
                      @Value("${booth.security.trusted-proxy-hops:0}") int trustedProxyHops,
                      StringRedisTemplate redis,
                      GatewayResponses responses) {
        this(secret, allowDevSecret, trustedProxyHops, responses,
                (token, adminPath) -> resolveFromSaToken(token, adminPath, redis));
    }

    AuthFilter(String secret, boolean allowDevSecret, int trustedProxyHops,
               GatewayResponses responses, IdentityResolver identityResolver) {
        RequestSigner.assertSecretSafe(secret, allowDevSecret);
        this.signer = new RequestSigner(secret);
        this.trustedProxyHops = Math.max(0, trustedProxyHops);
        this.responses = responses;
        this.identityResolver = identityResolver;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        PathContainer path = request.getPath().pathWithinApplication();
        boolean adminPath = ADMIN.matches(path);
        boolean appPath = APP.matches(path);
        String token = StpKit.bearerToken(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION));

        return Mono.fromCallable(() -> identityResolver.resolve(token, adminPath))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(identity -> {
                    if ((adminPath && identity.adminId() == null) || (appPath && identity.memberId() == null)) {
                        return responses.reject(exchange, HttpStatus.UNAUTHORIZED, Result.fail(CommonErrorCode.UNAUTHORIZED));
                    }
                    ServerHttpRequest mutated = request.mutate()
                            .headers(headers -> writeIdentity(headers, request, path, identity))
                            .build();
                    return chain.filter(exchange.mutate().request(mutated).build());
                });
    }

    private static Identity resolveFromSaToken(String token, boolean adminPath, StringRedisTemplate redis) {
        if (token == null) {
            return Identity.ANONYMOUS;
        }
        if (adminPath) {
            Object adminId = StpKit.ADMIN.getLoginIdByToken(token);
            if (adminId == null) {
                return Identity.ANONYMOUS;
            }
            String perms = redis.opsForValue().get(AdminPermsCache.key(adminId));
            return new Identity(null, adminId.toString(), perms == null ? "" : perms);
        }
        Object memberId = StpKit.MEMBER.getLoginIdByToken(token);
        return memberId == null ? Identity.ANONYMOUS : new Identity(memberId.toString(), null, null);
    }

    private void writeIdentity(HttpHeaders headers, ServerHttpRequest request, PathContainer path, Identity identity) {
        for (String name : AuthHeaders.GATEWAY_MANAGED) {
            headers.remove(name);
        }
        String clientIp = resolveClientIp(request, trustedProxyHops);
        if (StringUtils.hasText(clientIp)) {
            headers.set(AuthHeaders.CLIENT_IP, clientIp);
        }
        if (Identity.ANONYMOUS.equals(identity)) {
            return;
        }
        long now = System.currentTimeMillis() / 1000;
        String nonce = RequestSigner.randomNonce();
        String downstreamPath = stripFirstSegment(path);
        if (identity.memberId() != null) {
            headers.set(AuthHeaders.MEMBER_ID, identity.memberId());
        }
        if (identity.adminId() != null) {
            headers.set(AuthHeaders.ADMIN_ID, identity.adminId());
            headers.set(AuthHeaders.ADMIN_PERMS, identity.perms());
        }
        headers.set(AuthHeaders.AUTH_TIME, String.valueOf(now));
        headers.set(AuthHeaders.AUTH_NONCE, nonce);
        headers.set(AuthHeaders.AUTH_SIGN, signer.signIdentity(
                identity.memberId(), identity.adminId(), identity.perms(),
                request.getMethod().name(), downstreamPath, now, nonce));
    }

    static String resolveClientIp(ServerHttpRequest request, int trustedProxyHops) {
        InetSocketAddress remote = request.getRemoteAddress();
        String remoteIp = remote != null && remote.getAddress() != null
                ? remote.getAddress().getHostAddress()
                : (remote != null ? remote.getHostString() : null);
        if (trustedProxyHops <= 0) {
            return remoteIp;
        }
        String forwarded = request.getHeaders().getFirst("X-Forwarded-For");
        if (!StringUtils.hasText(forwarded)) {
            return remoteIp;
        }
        String[] parts = forwarded.split(",");
        int idx = Math.max(0, parts.length - trustedProxyHops);
        String candidate = parts[idx].trim();
        return StringUtils.hasText(candidate) ? candidate : remoteIp;
    }

    static String stripFirstSegment(PathContainer path) {
        StringBuilder sb = new StringBuilder();
        boolean skippedFirst = false;
        for (PathContainer.Element element : path.elements()) {
            if (element instanceof PathContainer.PathSegment seg) {
                if (!skippedFirst) {
                    skippedFirst = true;
                    continue;
                }
                sb.append('/').append(seg.valueToMatch());
            }
        }
        return RequestSigner.normalizePath(sb.toString());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }

    @FunctionalInterface
    interface IdentityResolver {
        Identity resolve(String token, boolean adminPath);
    }

    record Identity(String memberId, String adminId, String perms) {
        static final Identity ANONYMOUS = new Identity(null, null, null);
    }
}
