package com.booth.agent.write;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 定时回收超时滞留的 PENDING 写操作记录，避免进程崩溃导致部分唯一索引永久锁死。
 */
@Slf4j
@Component
public class WriteActionRecoveryTask {

    private final WriteActionRepository repository;
    private final long staleSeconds;

    @Autowired
    public WriteActionRecoveryTask(
            WriteActionRepository repository,
            @Value("${booth.agent.write.pending-stale-seconds:120}") long staleSeconds) {
        this.repository = repository;
        this.staleSeconds = Math.max(30L, staleSeconds);
    }

    @Scheduled(fixedDelayString = "${booth.agent.write.pending-recover-ms:60000}")
    public int recoverStuck() {
        int recovered = repository.recoverStuckPending(Duration.ofSeconds(staleSeconds));
        if (recovered > 0) {
            log.warn("recovered {} stuck PENDING write_action_log rows (> {}s) to NEED_RECONCILE",
                    recovered, staleSeconds);
        }
        return recovered;
    }
}
