package com.booth.agent.audit;

import com.booth.agent.support.Props;
import com.booth.agent.support.TestPg;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatTranscriptCleanupTaskTest {

    private JdbcTemplate jdbc;
    private ChatTranscriptRepository repository;
    private ChatTranscriptCleanupTask task;

    @BeforeEach
    void setUp() {
        TestPg.ensureStarted();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                TestPg.jdbcUrl(), TestPg.username(), TestPg.password()));
        repository = new ChatTranscriptRepository(jdbc);
        repository.ensureSchema();
        jdbc.update("DELETE FROM chat_transcript WHERE conversation_id LIKE 'conv-purge-%'");
        task = new ChatTranscriptCleanupTask(repository, Props.rules());
    }

    @Test
    void purgeExpiredRemovesOldRowsWhileKeepingRecentRows() {
        repository.append("conv-purge-old", "m1", "user", "old", null, null, null,
                Instant.now().minus(120, ChronoUnit.DAYS));
        repository.append("conv-purge-new", "m1", "user", "recent", null, null, null,
                Instant.now());

        int deleted = task.purgeExpired();

        assertTrue(deleted >= 1);
        List<Map<String, Object>> oldRows = repository.search(null, "conv-purge-old", null, 10);
        List<Map<String, Object>> newRows = repository.search(null, "conv-purge-new", null, 10);
        assertEquals(0, oldRows.size());
        assertEquals(1, newRows.size());
    }
}
