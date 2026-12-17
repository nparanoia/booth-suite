package com.booth.agent.security;

import com.booth.agent.common.Tokens;

/**
 * 已通过网关校验的前台会员身份。
 * 使用网关返回的稳定 {@code memberId}（前缀 {@code m:}）作为限流、会话与确认卡归属键，
 * 避免伪造/轮换 Bearer Token 绕过限流或串改归属。
 */
public record MemberPrincipal(Long memberId, String username, String token) {

    public String memberKey() {
        return memberId != null ? "m:" + memberId : Tokens.fingerprint(token);
    }
}
