package com.booth.agent.ops;

import com.booth.agent.support.TestPg;
import com.booth.agent.write.WriteActionRecord;
import com.booth.agent.write.WriteActionRepository;
import com.booth.agent.write.WriteActionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpsReconcileTest {

    private WriteActionRepository repository;

    @BeforeEach
    void setUp() {
        TestPg.ensureStarted();
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                TestPg.jdbcUrl(), TestPg.username(), TestPg.password()));
        repository = new WriteActionRepository(jdbc);
        repository.ensureSchema();
        jdbc.update("DELETE FROM write_action_log WHERE ticket_id LIKE 'ops-rec-%'");
    }

    @Test
    void listsNeedReconcileAndResolvesIdempotently() {
        WriteActionRecord pending = repository.insertPending(
                "ops-rec-1", "m-hash", "CANCEL_ORDER", "fp-1", "2026112800001", null,
                "conv-rec", "{}", 3);
        repository.markFailed(pending.id(), "商城响应超时", true);

        assertEquals(1, repository.countNeedReconcile());
        List<WriteActionRecord> list = repository.listNeedReconcile(50);
        assertTrue(list.stream().anyMatch(r -> r.id() == pending.id() && r.status() == WriteActionStatus.NEED_RECONCILE));

        assertTrue(repository.resolveByAdmin(pending.id(), true, "2026112800001", "核实已关闭"));
        assertFalse(repository.resolveByAdmin(pending.id(), true, "2026112800001", "重复点击"));

        WriteActionRecord after = repository.findByTicketId("ops-rec-1").orElseThrow();
        assertEquals(WriteActionStatus.SUCCESS, after.status());
        assertEquals("2026112800001", after.resultRef());
        assertEquals(0, repository.countNeedReconcile());
    }
}
