package com.booth.agent.write;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public class WriteActionRepository {

    private static final RowMapper<WriteActionRecord> ROW = (rs, i) -> new WriteActionRecord(
            rs.getLong("id"),
            rs.getString("ticket_id"),
            rs.getString("member_hash"),
            rs.getString("action"),
            rs.getString("param_fingerprint"),
            rs.getString("order_sn"),
            rs.getObject("order_item_id") == null ? null : rs.getLong("order_item_id"),
            rs.getString("conversation_id"),
            rs.getString("payload_json"),
            WriteActionStatus.valueOf(rs.getString("status")),
            rs.getInt("attempts"),
            rs.getInt("max_attempts"),
            rs.getString("last_error"),
            rs.getString("result_ref"),
            rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("updated_at").toInstant(),
            rs.getString("resolved_by")
    );

    private final JdbcTemplate jdbc;

    public WriteActionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    public void ensureSchema() {
        jdbc.execute(
                """
                        CREATE TABLE IF NOT EXISTS write_action_log (
                            id bigserial PRIMARY KEY,
                            ticket_id text NOT NULL UNIQUE,
                            member_hash text NOT NULL,
                            action text NOT NULL,
                            param_fingerprint text NOT NULL,
                            order_sn text NOT NULL,
                            order_item_id bigint,
                            conversation_id text,
                            payload_json text,
                            status text NOT NULL,
                            attempts int NOT NULL DEFAULT 0,
                            max_attempts int NOT NULL DEFAULT 3,
                            last_error text,
                            result_ref text,
                            resolved_by text,
                            created_at timestamptz NOT NULL DEFAULT now(),
                            updated_at timestamptz NOT NULL DEFAULT now()
                        )
                        """);
        jdbc.execute("ALTER TABLE write_action_log ADD COLUMN IF NOT EXISTS payload_json text");
        jdbc.execute("ALTER TABLE write_action_log ADD COLUMN IF NOT EXISTS resolved_by text");
        jdbc.execute("CREATE INDEX IF NOT EXISTS write_action_log_status_idx ON write_action_log (status, updated_at)");
        jdbc.execute("DROP INDEX IF EXISTS write_action_log_inflight_uk");
        jdbc.execute("""
                CREATE UNIQUE INDEX IF NOT EXISTS write_action_log_inflight_item_uk
                    ON write_action_log (order_sn, action, COALESCE(order_item_id, 0))
                    WHERE status IN ('PENDING', 'NEED_RECONCILE')
                """);
    }

    public Optional<WriteActionRecord> findById(long id) {
        List<WriteActionRecord> list = jdbc.query(
                "SELECT * FROM write_action_log WHERE id = ?", ROW, id);
        return list.stream().findFirst();
    }

    public Optional<WriteActionRecord> findByTicketId(String ticketId) {
        List<WriteActionRecord> list = jdbc.query(
                "SELECT * FROM write_action_log WHERE ticket_id = ?", ROW, ticketId);
        return list.stream().findFirst();
    }

    public WriteActionRecord insertPending(String ticketId, String memberHash, String action, String fingerprint,
                                           String orderSn, Long orderItemId, String conversationId,
                                           String payloadJson, int maxAttempts) {
        Instant now = Instant.now();
        jdbc.update(
                """
                        INSERT INTO write_action_log
                        (ticket_id, member_hash, action, param_fingerprint, order_sn, order_item_id,
                         conversation_id, payload_json, status, attempts, max_attempts, created_at, updated_at)
                        VALUES (?,?,?,?,?,?,?,?,?,0,?,?,?)
                        """,
                ticketId, memberHash, action, fingerprint, orderSn, orderItemId, conversationId, payloadJson,
                WriteActionStatus.PENDING.name(), maxAttempts, Timestamp.from(now), Timestamp.from(now));
        return findByTicketId(ticketId).orElseThrow(() -> new IllegalStateException("write_action_log insert missing: " + ticketId));
    }

    public boolean claimForReconcile(long id) {
        int updated = jdbc.update(
                """
                        UPDATE write_action_log
                        SET status = 'PENDING', updated_at = now()
                        WHERE id = ? AND status = 'NEED_RECONCILE'
                        """,
                id);
        return updated == 1;
    }

    public void markSuccess(long id, String resultRef) {
        jdbc.update(
                """
                        UPDATE write_action_log
                        SET status = 'SUCCESS', result_ref = ?, last_error = NULL,
                            attempts = attempts + 1, updated_at = now()
                        WHERE id = ?
                        """,
                resultRef, id);
    }

    public void markFailed(long id, String error, boolean needReconcile) {
        WriteActionStatus status = needReconcile ? WriteActionStatus.NEED_RECONCILE : WriteActionStatus.FAILED;
        jdbc.update(
                """
                        UPDATE write_action_log
                        SET status = ?, last_error = ?, attempts = attempts + 1, updated_at = now()
                        WHERE id = ?
                        """,
                status.name(), error, id);
    }

    /** 查证阶段发生瞬态异常时仅释放回 NEED_RECONCILE，不消耗重试次数，不破坏部分唯一锁。 */
    public void releaseBackToReconcile(long id, String error) {
        jdbc.update(
                """
                        UPDATE write_action_log
                        SET status = 'NEED_RECONCILE', last_error = ?, updated_at = now()
                        WHERE id = ? AND status = 'PENDING'
                        """,
                error, id);
    }

    /** 将长时间卡在 PENDING（进程崩溃/重启残留）的记录回收转入 NEED_RECONCILE。 */
    public int recoverStuckPending(Duration staleAfter) {
        Instant cutoff = Instant.now().minus(staleAfter == null ? Duration.ofMinutes(2) : staleAfter);
        return jdbc.update(
                """
                        UPDATE write_action_log
                        SET status = 'NEED_RECONCILE',
                            last_error = COALESCE(last_error, '进程异常中断，已自动转入待核对'),
                            updated_at = now()
                        WHERE status = 'PENDING' AND updated_at < ?
                        """,
                Timestamp.from(cutoff));
    }

    public int countNeedReconcile() {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM write_action_log WHERE status = 'NEED_RECONCILE'", Integer.class);
        return count == null ? 0 : count;
    }

    public List<WriteActionRecord> listNeedReconcile(int limit) {
        int cap = Math.min(Math.max(limit, 1), 200);
        return jdbc.query(
                "SELECT * FROM write_action_log WHERE status = 'NEED_RECONCILE' ORDER BY updated_at DESC LIMIT ?",
                ROW, cap);
    }

    public boolean resolveByAdmin(long id, boolean succeeded, String resultRef, String note) {
        return resolveByAdmin(id, succeeded, resultRef, note, "admin");
    }

    public boolean resolveByAdmin(long id, boolean succeeded, String resultRef, String note, String resolvedBy) {
        String resolver = resolvedBy == null || resolvedBy.isBlank() ? "admin" : resolvedBy.trim();
        if (succeeded) {
            int updated = jdbc.update(
                    """
                            UPDATE write_action_log
                            SET status = 'SUCCESS', result_ref = ?, last_error = NULL,
                                resolved_by = ?, updated_at = now()
                            WHERE id = ? AND status = 'NEED_RECONCILE'
                            """,
                    resultRef, resolver, id);
            return updated == 1;
        }
        int updated = jdbc.update(
                """
                        UPDATE write_action_log
                        SET status = 'FAILED', last_error = ?, resolved_by = ?, updated_at = now()
                        WHERE id = ? AND status = 'NEED_RECONCILE'
                        """,
                note == null || note.isBlank() ? "管理员人工核销失败" : note.trim(), resolver, id);
        return updated == 1;
    }
}
