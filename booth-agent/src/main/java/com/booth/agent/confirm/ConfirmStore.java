package com.booth.agent.confirm;

import java.time.Duration;

public interface ConfirmStore {

    void save(String key, String json, Duration ttl);

    String get(String key);

    /** @return 这一次确实删掉了已存在的值 */
    boolean delete(String key);

    /** 原子写入（若不存在）。 */
    default boolean setIfAbsent(String key, String value, Duration ttl) {
        if (get(key) != null) {
            return false;
        }
        save(key, value, ttl);
        return true;
    }

    /** 尝试获取短时分布式锁，成功返回锁令牌，否则返回 null。 */
    default String tryLock(String key, Duration ttl) {
        return "local";
    }

    /** 释放 {@link #tryLock} 获取的锁。 */
    default void unlock(String key, String token) {
    }
}
