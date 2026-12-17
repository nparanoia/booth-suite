package com.booth.agent.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.config.BoothAgentProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 运营接口只认 booth-cloud 管理员 Token，避免任何人匿名拉客服统计。
 * 校验成功的结果本地短缓存 30 秒，减少高频刷新时对网关的重复鉴权请求。
 */
@Service
public class OpsAuthService {

    private static final Duration CACHE_TTL = Duration.ofSeconds(30);
    private static final int MAX_CACHE_SIZE = 512;

    private final RestClient restClient;
    private final ConcurrentHashMap<String, CachedAdmin> verifiedCache = new ConcurrentHashMap<>();

    public OpsAuthService(RestClient.Builder restClientBuilder, BoothAgentProperties properties) {
        this.restClient = restClientBuilder
                .baseUrl(properties.gatewayBaseUrl())
                .build();
    }

    public AdminPrincipal requireAdmin(String authorization) {
        String token = Tokens.bearer(authorization);
        String fingerprint = Tokens.fingerprint(token);
        Instant now = Instant.now();
        CachedAdmin cached = verifiedCache.get(fingerprint);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return cached.principal();
        }
        try {
            JsonNode body = restClient.get()
                    .uri("/user/admin/auth/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode data = body == null ? null : body.path("data");
            if (body == null || body.path("code").asInt(-1) != 0
                    || data == null || data.isMissingNode() || data.isNull()) {
                verifiedCache.remove(fingerprint);
                throw new ApiException(403, 40301, "需要有效的管理员登录");
            }
            Long id = data.path("id").canConvertToLong() ? data.path("id").asLong() : null;
            String rawName = data.path("username").asText(null);
            String username = StringUtils.hasText(rawName) ? rawName.trim() : null;
            AdminPrincipal principal = new AdminPrincipal(id, username);
            if (verifiedCache.size() >= MAX_CACHE_SIZE) {
                verifiedCache.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
                if (verifiedCache.size() >= MAX_CACHE_SIZE) {
                    verifiedCache.clear();
                }
            }
            verifiedCache.put(fingerprint, new CachedAdmin(principal, now.plus(CACHE_TTL)));
            return principal;
        } catch (ApiException exception) {
            throw exception;
        } catch (RestClientResponseException exception) {
            verifiedCache.remove(fingerprint);
            throw new ApiException(403, 40301, "管理员鉴权失败");
        } catch (RuntimeException exception) {
            throw new ApiException(503, 50301, "无法校验管理员身份，请确认商城网关可用");
        }
    }

    public record AdminPrincipal(Long id, String username) {
        public String displayName() {
            if (StringUtils.hasText(username)) {
                return username;
            }
            return id == null ? "admin" : "admin:" + id;
        }
    }

    private record CachedAdmin(AdminPrincipal principal, Instant expiresAt) {
    }
}
