package com.booth.agent.knowledge;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class KnowledgeStore {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public KnowledgeStore(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public void ensureSchema() {
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS vector");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS knowledge_chunk (
                    id bigserial PRIMARY KEY,
                    source text NOT NULL,
                    heading text NOT NULL,
                    content text NOT NULL,
                    embedding vector(256) NOT NULL,
                    embedder_name text NOT NULL DEFAULT 'ngram',
                    content_hash text,
                    valid_from timestamptz,
                    valid_to timestamptz
                )
                """);
        try {
            jdbc.execute("ALTER TABLE knowledge_chunk ADD COLUMN IF NOT EXISTS embedder_name text NOT NULL DEFAULT 'ngram'");
            jdbc.execute("ALTER TABLE knowledge_chunk ADD COLUMN IF NOT EXISTS content_hash text");
            jdbc.execute("ALTER TABLE knowledge_chunk ADD COLUMN IF NOT EXISTS valid_from timestamptz");
            jdbc.execute("ALTER TABLE knowledge_chunk ADD COLUMN IF NOT EXISTS valid_to timestamptz");
        } catch (RuntimeException ignored) {
            // 旧库兼容：部分驱动对 IF NOT EXISTS 支持不一，忽略重复列
        }
        jdbc.execute("""
                CREATE INDEX IF NOT EXISTS knowledge_chunk_embedding_hnsw
                    ON knowledge_chunk USING hnsw (embedding vector_cosine_ops)
                """);
        jdbc.execute("""
                CREATE INDEX IF NOT EXISTS knowledge_chunk_embedder_idx
                    ON knowledge_chunk (embedder_name, source)
                """);
        try {
            jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");
            jdbc.execute("""
                    CREATE INDEX IF NOT EXISTS knowledge_chunk_text_trgm_idx
                        ON knowledge_chunk USING gin ((heading || ' ' || content) gin_trgm_ops)
                    """);
        } catch (RuntimeException ignored) {
            // 非超级用户或精简 Postgres 环境无 pg_trgm 时不影响功能
        }
    }

    public void replaceAll(List<Row> rows) {
        transaction.executeWithoutResult(status -> {
            jdbc.update("DELETE FROM knowledge_chunk");
            insertAll(rows);
        });
    }

    public void replaceSource(String source, String embedderName, List<Row> rows) {
        transaction.executeWithoutResult(status -> {
            deleteSource(source, embedderName);
            insertAll(rows);
        });
    }

    public void insert(Row row) {
        insertAll(List.of(row));
    }

    public void deleteSource(String source) {
        jdbc.update("DELETE FROM knowledge_chunk WHERE source = ?", source);
    }

    public void deleteSource(String source, String embedderName) {
        jdbc.update("DELETE FROM knowledge_chunk WHERE source = ? AND embedder_name = ?",
                source, normalizedEmbedder(embedderName));
    }

    public Map<String, String> findSourceHashes(String embedderName) {
        String emb = normalizedEmbedder(embedderName);
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT source, MIN(content_hash) AS min_hash, MAX(content_hash) AS max_hash
                FROM knowledge_chunk
                WHERE embedder_name = ? AND content_hash IS NOT NULL
                GROUP BY source
                """, emb);
        Map<String, String> result = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String src = (String) row.get("source");
            String minHash = (String) row.get("min_hash");
            String maxHash = (String) row.get("max_hash");
            if (src != null && minHash != null && minHash.equals(maxHash)) {
                result.put(src, minHash);
            }
        }
        return result;
    }

    public List<Row> nearest(String vectorLiteral, int limit) {
        return nearest(vectorLiteral, "ngram", limit);
    }

    private static final RowMapper<Row> ROW_MAPPER = (rs, rowNum) -> new Row(
            rs.getString("source"),
            rs.getString("heading"),
            rs.getString("content"),
            rs.getDouble("cosine"),
            null,
            rs.getString("embedder_name"),
            rs.getString("content_hash"),
            toInstant(rs.getTimestamp("valid_from")),
            toInstant(rs.getTimestamp("valid_to"))
    );

    public List<Row> nearest(String vectorLiteral, String embedderName, int limit) {
        String emb = normalizedEmbedder(embedderName);
        return jdbc.query("""
                SELECT source, heading, content,
                       1 - (embedding <=> CAST(? AS vector)) AS cosine,
                       embedder_name, content_hash, valid_from, valid_to
                FROM knowledge_chunk
                WHERE embedder_name = ?
                  AND (valid_from IS NULL OR valid_from <= now())
                  AND (valid_to IS NULL OR valid_to >= now())
                ORDER BY embedding <=> CAST(? AS vector)
                LIMIT ?
                """, ROW_MAPPER, vectorLiteral, emb, vectorLiteral, limit);
    }

    /** 基于 pg_trgm 三元组相似度补充检索，兼容未启用 pg_trgm 扩展的精简库。 */
    public List<Row> trigramNearest(String question, String vectorLiteral, String embedderName, int limit) {
        if (question == null || question.isBlank()) {
            return List.of();
        }
        String emb = normalizedEmbedder(embedderName);
        String query = question.trim();
        int cap = Math.min(Math.max(limit, 1), 16);
        try {
            return jdbc.query("""
                    SELECT source, heading, content,
                           1 - (embedding <=> CAST(? AS vector)) AS cosine,
                           embedder_name, content_hash, valid_from, valid_to
                    FROM knowledge_chunk
                    WHERE embedder_name = ?
                      AND (valid_from IS NULL OR valid_from <= now())
                      AND (valid_to IS NULL OR valid_to >= now())
                      AND similarity(heading || ' ' || content, ?) >= 0.08
                    ORDER BY similarity(heading || ' ' || content, ?) DESC
                    LIMIT ?
                    """, ROW_MAPPER, vectorLiteral, emb, query, query, cap);
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    public List<Row> containing(String phrase, String vectorLiteral) {
        return containing(phrase, vectorLiteral, "ngram");
    }

    public List<Row> containing(String phrase, String vectorLiteral, String embedderName) {
        if (phrase == null || phrase.isBlank()) {
            return List.of();
        }
        return containingAny(List.of(phrase), vectorLiteral, embedderName, 16);
    }

    /** 单次查询匹配任意候选短语（LIKE ANY），避免每问句循环发出几十条 SQL。 */
    public List<Row> containingAny(List<String> phrases, String vectorLiteral, String embedderName, int limit) {
        if (phrases == null || phrases.isEmpty()) {
            return List.of();
        }
        String[] patterns = phrases.stream()
                .filter(p -> p != null && !p.isBlank())
                .distinct()
                .map(KnowledgeStore::likePatternBackslash)
                .toArray(String[]::new);
        if (patterns.length == 0) {
            return List.of();
        }
        String emb = normalizedEmbedder(embedderName);
        int cap = Math.min(Math.max(limit, 1), 32);
        String sql = """
                SELECT source, heading, content,
                       1 - (embedding <=> CAST(? AS vector)) AS cosine,
                       embedder_name, content_hash, valid_from, valid_to
                FROM knowledge_chunk
                WHERE embedder_name = ?
                  AND ((heading || ' ' || content) LIKE ANY (?))
                  AND (valid_from IS NULL OR valid_from <= now())
                  AND (valid_to IS NULL OR valid_to >= now())
                ORDER BY embedding <=> CAST(? AS vector)
                LIMIT ?
                """;
        return jdbc.query(con -> {
            PreparedStatement ps = con.prepareStatement(sql);
            Array pgPatterns = con.createArrayOf("text", patterns);
            ps.setString(1, vectorLiteral);
            ps.setString(2, emb);
            ps.setArray(3, pgPatterns);
            ps.setString(4, vectorLiteral);
            ps.setInt(5, cap);
            return ps;
        }, ROW_MAPPER);
    }

    public List<Map<String, Object>> listAll(int limit) {
        return jdbc.queryForList("""
                SELECT id, source, heading, left(content, 200) AS content_preview,
                       embedder_name, valid_from, valid_to
                FROM knowledge_chunk
                ORDER BY id DESC
                LIMIT ?
                """, Math.min(Math.max(limit, 1), 200));
    }

    private void insertAll(List<Row> rows) {
        for (Row row : rows) {
            jdbc.update("""
                    INSERT INTO knowledge_chunk
                    (source, heading, content, embedding, embedder_name, content_hash, valid_from, valid_to)
                    VALUES (?, ?, ?, CAST(? AS vector), ?, ?, ?, ?)
                    """, row.source(), row.heading(), row.content(), row.vectorLiteral(),
                    normalizedEmbedder(row.embedderName()),
                    row.contentHash(),
                    row.validFrom() == null ? null : Timestamp.from(row.validFrom()),
                    row.validTo() == null ? null : Timestamp.from(row.validTo()));
        }
    }

    private static String normalizedEmbedder(String embedderName) {
        return embedderName == null || embedderName.isBlank() ? "ngram" : embedderName.trim();
    }

    private static Instant toInstant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    /** PostgreSQL 默认转义符为反斜杠 \；LIKE ANY 不支持自定义 ESCAPE 子句。 */
    private static String likePatternBackslash(String phrase) {
        String escaped = phrase
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    public record Row(String source, String heading, String content, double cosine, String vectorLiteral,
                      String embedderName, String contentHash, Instant validFrom, Instant validTo) {
        public Row(String source, String heading, String content, double cosine) {
            this(source, heading, content, cosine, null, "ngram", null, null, null);
        }

        public Row(String source, String heading, String content, double cosine, String vectorLiteral) {
            this(source, heading, content, cosine, vectorLiteral, "ngram", null, null, null);
        }

        public Row(String source, String heading, String content, double cosine, String vectorLiteral,
                   Instant validFrom, Instant validTo) {
            this(source, heading, content, cosine, vectorLiteral, "ngram", null, validFrom, validTo);
        }

        public Row(String source, String heading, String content, double cosine, String vectorLiteral,
                   String embedderName, Instant validFrom, Instant validTo) {
            this(source, heading, content, cosine, vectorLiteral, embedderName, null, validFrom, validTo);
        }
    }
}
