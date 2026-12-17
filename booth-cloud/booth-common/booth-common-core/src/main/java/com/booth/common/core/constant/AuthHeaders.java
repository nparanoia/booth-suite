package com.booth.common.core.constant;

/**
 * 网关鉴权通过后写入下游请求的身份头。下游服务只信任这些头，不自己解析 Token；
 * 网关必须先删除客户端自带的同名头，否则客户端可以伪造身份。
 * 身份头连同方法、路径、时间戳与随机 Nonce 由网关签名，下游验签并防重放，防止绕过网关或重放攻击。
 */
public final class AuthHeaders {

    public static final String MEMBER_ID = "X-Member-Id";
    public static final String ADMIN_ID = "X-Admin-Id";
    /** 管理员权限码，逗号分隔；超级管理员为 * */
    public static final String ADMIN_PERMS = "X-Admin-Perms";
    public static final String AUTH_TIME = "X-Auth-Time";
    public static final String AUTH_NONCE = "X-Auth-Nonce";
    public static final String AUTH_SIGN = "X-Auth-Sign";
    /** 网关按受信任代理跳数解析后的客户端真实 IP */
    public static final String CLIENT_IP = "X-Client-Ip";

    /** 服务间调用 /inner 接口时由 Feign 自动附加 */
    public static final String INNER_TIME = "X-Inner-Time";
    public static final String INNER_NONCE = "X-Inner-Nonce";
    public static final String INNER_SIGN = "X-Inner-Sign";

    /** 网关转发前必须删除的全部头，客户端不能自己带 */
    public static final String[] GATEWAY_MANAGED = {
            MEMBER_ID, ADMIN_ID, ADMIN_PERMS, AUTH_TIME, AUTH_NONCE, AUTH_SIGN, CLIENT_IP,
            INNER_TIME, INNER_NONCE, INNER_SIGN
    };

    private AuthHeaders() {
    }
}
