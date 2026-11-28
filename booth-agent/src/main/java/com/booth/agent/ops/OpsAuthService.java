package com.booth.agent.ops;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.config.BoothAgentProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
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
    private final ConcurrentHashMap<String, Instant> verifiedCache = new ConcurrentHashMap<>();

    public OpsAuthService(RestClient.Builder restClientBuilder, BoothAgentProperties properties) {
        this.restClient = restClientBuilder
                .baseUrl(properties.gatewayBaseUrl())
                .build();
    }

    public void requireAdmin(String authorization) {
        String token = Tokens.bearer(authorization);
        String fingerprint = Tokens.fingerprint(token);
        Instant now = Instant.now();
        Instant expiresAt = verifiedCache.get(fingerprint);
        if (expiresAt != null && expiresAt.isAfter(now)) {
            return;
        }
        try {
            JsonNode body = restClient.get()
                    .uri("/user/admin/auth/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(JsonNode.class);
            if (body == null || body.path("code").asInt(-1) != 0 || body.path("data").isMissingNode()) {
                verifiedCache.remove(fingerprint);
                throw new ApiException(403, 40301, "需要有效的管理员登录");
            }
            if (verifiedCache.size() >= MAX_CACHE_SIZE) {
                verifiedCache.clear();
            }
            verifiedCache.put(fingerprint, now.plus(CACHE_TTL));
        } catch (ApiException exception) {
            throw exception;
        } catch (RestClientResponseException exception) {
            verifiedCache.remove(fingerprint);
            throw new ApiException(403, 40301, "管理员鉴权失败");
        } catch (RuntimeException exception) {
            throw new ApiException(503, 50301, "无法校验管理员身份，请确认商城网关可用");
        }
    }
}
