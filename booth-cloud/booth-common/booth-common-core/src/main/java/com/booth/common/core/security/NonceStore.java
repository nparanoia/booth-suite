package com.booth.common.core.security;

import java.time.Duration;

public interface NonceStore {

    /**
     * 记录请求 Nonce，防止重放窗口内的重复使用。
     *
     * @return 首次记录返回 true；窗口内已存在返回 false
     */
    boolean markIfAbsent(String key, Duration ttl);
}
