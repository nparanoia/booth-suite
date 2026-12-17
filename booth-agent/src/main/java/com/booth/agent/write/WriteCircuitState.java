package com.booth.agent.write;

import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 写操作运行时熔断开关：优先读 Redis，其次读内存覆盖值，最后回退配置默认值。
 */
@Slf4j
@Component
public class WriteCircuitState {

    private static final String KEY = "booth:agent:circuit:write";
    private static final Duration KEY_TTL = Duration.ofDays(30);

    private final BoothAgentProperties properties;
    private final ConfirmStore store;
    private final AtomicReference<Boolean> localOverride = new AtomicReference<>();

    public WriteCircuitState(BoothAgentProperties properties) {
        this(properties, (ConfirmStore) null);
    }

    public WriteCircuitState(BoothAgentProperties properties, ConfirmStore store) {
        this.properties = properties;
        this.store = store;
    }

    @Autowired
    public WriteCircuitState(BoothAgentProperties properties, ObjectProvider<ConfirmStore> storeProvider) {
        this(properties, storeProvider == null ? null : storeProvider.getIfAvailable());
    }

    public boolean isOpen() {
        if (store != null) {
            try {
                String value = store.get(KEY);
                if ("true".equalsIgnoreCase(value)) {
                    return true;
                }
                if ("false".equalsIgnoreCase(value)) {
                    return false;
                }
            } catch (RuntimeException exception) {
                log.warn("读取写熔断开关失败，回退本地状态: {}", exception.getMessage());
            }
        }
        Boolean override = localOverride.get();
        if (override != null) {
            return override;
        }
        return properties != null
                && properties.agent() != null
                && properties.agent().governance() != null
                && properties.agent().governance().writeCircuitOpen();
    }

    public void setOpen(boolean open) {
        localOverride.set(open);
        if (store != null) {
            try {
                store.save(KEY, String.valueOf(open), KEY_TTL);
            } catch (RuntimeException exception) {
                log.warn("写入写熔断开关失败，已更新本机内存状态: {}", exception.getMessage());
            }
        }
    }
}
