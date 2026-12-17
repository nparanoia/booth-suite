package com.booth.api.config;

import com.booth.common.core.constant.AuthHeaders;
import com.booth.common.core.security.RequestSigner;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

import java.net.URI;

/**
 * 调用方引入 openfeign 后自动生效：通过本模块的 Feign 契约调用其他服务时附加服务间签名，提供方由 IdentityFilter 校验。
 * 按接口所在包判断而不是按路径：@FeignClient 的 path 会并入目标地址，拦截器里按完整路径 + 方法 + 请求体摘要 + Nonce 签名；
 * 同时保证签名不会带给第三方接口。
 */
@AutoConfiguration
@ConditionalOnClass(RequestInterceptor.class)
public class InnerAuthAutoConfiguration {

    private static final String CONTRACT_PACKAGE = "com.booth.api";

    @Bean
    public RequestInterceptor innerAuthRequestInterceptor(
            @Value("${booth.security.secret}") String secret,
            @Value("${booth.security.allow-dev-secret:false}") boolean allowDevSecret) {
        RequestSigner.assertSecretSafe(secret, allowDevSecret);
        RequestSigner signer = new RequestSigner(secret);
        return template -> {
            if (template.feignTarget() == null
                    || !template.feignTarget().type().getPackageName().startsWith(CONTRACT_PACKAGE)) {
                return;
            }
            long now = System.currentTimeMillis() / 1000;
            String nonce = RequestSigner.randomNonce();
            String fullPath = resolveFullPath(template);
            String bodyHash = RequestSigner.sha256Hex(template.body());
            template.removeHeader(AuthHeaders.INNER_TIME);
            template.removeHeader(AuthHeaders.INNER_NONCE);
            template.removeHeader(AuthHeaders.INNER_SIGN);
            template.header(AuthHeaders.INNER_TIME, String.valueOf(now));
            template.header(AuthHeaders.INNER_NONCE, nonce);
            template.header(AuthHeaders.INNER_SIGN, signer.signInner(template.method(), fullPath, bodyHash, now, nonce));
        };
    }

    static String resolveFullPath(RequestTemplate template) {
        String basePath = "";
        if (template.feignTarget() != null && template.feignTarget().url() != null) {
            try {
                String rawPath = URI.create(template.feignTarget().url()).getRawPath();
                if (rawPath != null) {
                    basePath = rawPath;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        String relPath = template.path() == null ? "" : template.path();
        String combined = RequestSigner.normalizePath(basePath + "/" + relPath);
        try {
            String decoded = URI.create(combined).getPath();
            return RequestSigner.normalizePath(decoded != null ? decoded : combined);
        } catch (IllegalArgumentException e) {
            return combined;
        }
    }
}
