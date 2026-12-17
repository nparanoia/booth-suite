CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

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
);

ALTER TABLE knowledge_chunk ADD COLUMN IF NOT EXISTS embedder_name text NOT NULL DEFAULT 'ngram';
ALTER TABLE knowledge_chunk ADD COLUMN IF NOT EXISTS content_hash text;

CREATE INDEX IF NOT EXISTS knowledge_chunk_embedding_hnsw
    ON knowledge_chunk USING hnsw (embedding vector_cosine_ops);

CREATE INDEX IF NOT EXISTS knowledge_chunk_embedder_idx
    ON knowledge_chunk (embedder_name, source);

CREATE INDEX IF NOT EXISTS knowledge_chunk_text_trgm_idx
    ON knowledge_chunk USING gin ((heading || ' ' || content) gin_trgm_ops);

-- 写操作幂等与审计日志：消费确认票后落 PENDING，再调商城；超时/服务不可用标 NEED_RECONCILE，再次确认先查证再决定是否重放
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
);

ALTER TABLE write_action_log ADD COLUMN IF NOT EXISTS resolved_by text;

CREATE INDEX IF NOT EXISTS write_action_log_status_idx
    ON write_action_log (status, updated_at);

DROP INDEX IF EXISTS write_action_log_inflight_uk;
CREATE UNIQUE INDEX IF NOT EXISTS write_action_log_inflight_item_uk
    ON write_action_log (order_sn, action, COALESCE(order_item_id, 0))
    WHERE status IN ('PENDING', 'NEED_RECONCILE');

-- 确认写操作审计（成功记录不会被后来的失败覆盖）
CREATE TABLE IF NOT EXISTS confirm_audit (
    ticket_id text PRIMARY KEY,
    member_hash text NOT NULL,
    action text NOT NULL,
    order_sn text,
    order_item_id bigint,
    conversation_id text,
    success boolean NOT NULL,
    code int NOT NULL,
    result_ref text,
    message text,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS confirm_audit_member_idx
    ON confirm_audit (member_hash, created_at DESC);

-- 对话取证（投诉/纠纷可按会话或单号查阅）
CREATE TABLE IF NOT EXISTS chat_transcript (
    id bigserial PRIMARY KEY,
    conversation_id text NOT NULL,
    member_hash text NOT NULL,
    role text NOT NULL,
    content text NOT NULL,
    intent text,
    order_sn text,
    tools text,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS chat_transcript_conv_idx
    ON chat_transcript (conversation_id, created_at);

CREATE INDEX IF NOT EXISTS chat_transcript_member_idx
    ON chat_transcript (member_hash, created_at DESC);

CREATE INDEX IF NOT EXISTS chat_transcript_order_idx
    ON chat_transcript (order_sn, created_at DESC);
