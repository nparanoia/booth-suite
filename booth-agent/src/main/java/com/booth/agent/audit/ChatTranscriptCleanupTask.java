package com.booth.agent.audit;

import com.booth.agent.config.BoothAgentProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 按保留天数定期清理过期对话取证记录。 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChatTranscriptCleanupTask {

    private final ChatTranscriptRepository repository;
    private final BoothAgentProperties properties;

    @Scheduled(cron = "${booth.agent.support.purge-cron:0 30 3 * * *}")
    public int purgeExpired() {
        int days = properties.agent().support().chatRetentionDays();
        int deleted = repository.purgeOlderThanDays(days);
        if (deleted > 0) {
            log.info("purged {} chat_transcript rows older than {} days", deleted, days);
        }
        return deleted;
    }
}
