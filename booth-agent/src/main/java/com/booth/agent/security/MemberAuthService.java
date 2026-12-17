package com.booth.agent.security;

import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.config.BoothAgentProperties;
import com.fasterxml.jackson.databind.JsonNode;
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
 * 向 booth-cloud 网关校验会员 Bearer Token，提取稳定的 memberId。
 * 校验结果本地短缓存 30 秒，减少高频对话对网关 /members/me 的重复请求。
 */
@Service
public class MemberAuthService {

    private static final Duration CACHE_TTL = Duration.ofSeconds(30);
    private static final int MAX_CACHE_SIZE = 2048;

    private final RestClient restClient;
    private final ConcurrentHashMap<String, CachedMember> verifiedCache = new ConcurrentHashMap<>();

    public MemberAuthService(RestClient.Builder restClientBuilder, BoothAgentProperties properties) {
        this.restClient = restClientBuilder
                .baseUrl(properties.gatewayBaseUrl())
                .build();
    }

    public MemberPrincipal requireMember(String authorization) {
        String token = Tokens.bearer(authorization);
        String fingerprint = Tokens.fingerprint(token);
        Instant now = Instant.now();
        CachedMember cached = verifiedCache.get(fingerprint);
        if (cached != null && cached.expiresAt().isAfter(now)) {
            return new MemberPrincipal(cached.memberId(), cached.username(), token);
        }
        try {
            JsonNode body = restClient.get()
                    .uri("/user/app/members/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode data = body == null ? null : body.path("data");
            if (body == null || body.path("code").asInt(-1) != 0
                    || data == null || data.isMissingNode() || !data.path("id").canConvertToLong()) {
                verifiedCache.remove(fingerprint);
                throw new ApiException(401, 40100, "未登录或登录已过期");
            }
            long memberId = data.path("id").asLong();
            if (memberId <= 0) {
                verifiedCache.remove(fingerprint);
                throw new ApiException(401, 40100, "未登录或登录已过期");
            }
            String rawUsername = data.path("username").asText(null);
            String username = StringUtils.hasText(rawUsername) ? rawUsername.trim() : null;
            if (verifiedCache.size() >= MAX_CACHE_SIZE) {
                verifiedCache.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
                if (verifiedCache.size() >= MAX_CACHE_SIZE) {
                    verifiedCache.clear();
                }
            }
            verifiedCache.put(fingerprint, new CachedMember(memberId, username, now.plus(CACHE_TTL)));
            return new MemberPrincipal(memberId, username, token);
        } catch (ApiException exception) {
            throw exception;
        } catch (RestClientResponseException exception) {
            verifiedCache.remove(fingerprint);
            throw new ApiException(401, 40100, "未登录或登录已过期");
        } catch (RuntimeException exception) {
            throw new ApiException(503, 50301, "无法校验会员身份，请确认商城网关可用");
        }
    }

    public void invalidate(String token) {
        if (StringUtils.hasText(token)) {
            verifiedCache.remove(Tokens.fingerprint(token));
        }
    }

    private record CachedMember(Long memberId, String username, Instant expiresAt) {
    }
}
