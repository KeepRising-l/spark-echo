-- SparkEcho（星火回声）PostgreSQL 16 + pgvector 初始化脚本
-- 核心原则：草稿区（chat_*）与成品/RAG区（knowledge_*）物理隔离，单库统一业务与向量

CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- 1. 用户表（MVP 内置默认用户 id=1，支持 X-User-Id 切换）
CREATE TABLE IF NOT EXISTS sys_user (
    id                BIGSERIAL    PRIMARY KEY,
    username          VARCHAR(64)  NOT NULL,
    daily_token_limit INT          NOT NULL DEFAULT 100000,
    status            SMALLINT     NOT NULL DEFAULT 1, -- 1正常 0禁用
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_username UNIQUE (username)
);

-- 2. 划词会话表（草稿区主表，不直接建向量）
CREATE TABLE IF NOT EXISTS chat_session (
    id            BIGSERIAL     PRIMARY KEY,
    user_id       BIGINT        NOT NULL REFERENCES sys_user (id),
    title         VARCHAR(128)  NOT NULL DEFAULT '',
    selected_text TEXT          NOT NULL DEFAULT '',
    source_url    VARCHAR(1024) NOT NULL DEFAULT '',
    review_status SMALLINT      NOT NULL DEFAULT 0, -- 0待复盘 1已沉淀 2已忽略
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_user_review_time
    ON chat_session (user_id, review_status, created_at);

-- 3. 对话消息表（草稿区明细）
CREATE TABLE IF NOT EXISTS chat_message (
    id             BIGSERIAL    PRIMARY KEY,
    session_id     BIGINT       NOT NULL REFERENCES chat_session (id) ON DELETE CASCADE,
    role           VARCHAR(16)  NOT NULL, -- USER / ASSISTANT / TOOL
    content        TEXT         NOT NULL,
    tool_name      VARCHAR(64),
    cited_card_ids JSONB        NOT NULL DEFAULT '[]'::jsonb,
    token_usage    INT          NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_session_time
    ON chat_message (session_id, created_at);

-- 4. 后台异步复盘任务表（调度区，Phase 3 启用 RabbitMQ 消费）
CREATE TABLE IF NOT EXISTS review_task (
    id             BIGSERIAL    PRIMARY KEY,
    user_id        BIGINT       NOT NULL REFERENCES sys_user (id),
    biz_date       DATE         NOT NULL,
    trigger_type   VARCHAR(16)  NOT NULL, -- SCHEDULED / MANUAL
    idempotent_key VARCHAR(128) NOT NULL,
    status         VARCHAR(16)  NOT NULL DEFAULT 'PENDING', -- PENDING / RUNNING / SUCCESS / FAILED
    retry_count    INT          NOT NULL DEFAULT 0,
    error_msg      TEXT,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_idempotent_key UNIQUE (idempotent_key)
);

CREATE INDEX IF NOT EXISTS idx_user_date
    ON review_task (user_id, biz_date);

-- 5. 知识卡片/顽固盲区表（成品区）
CREATE TABLE IF NOT EXISTS knowledge_card (
    id                 BIGSERIAL    PRIMARY KEY,
    user_id            BIGINT       NOT NULL REFERENCES sys_user (id),
    title              VARCHAR(200) NOT NULL,
    summary            TEXT         NOT NULL, -- 干净的 Markdown 总结
    tags               JSONB        NOT NULL DEFAULT '[]'::jsonb,
    domain             VARCHAR(64)  NOT NULL DEFAULT '其他', -- 受控一级知识体系
    mastery_status     VARCHAR(16)  NOT NULL DEFAULT 'LEARNING', -- LEARNING / MASTERED
    ask_count          INT          NOT NULL DEFAULT 1, -- 反复问到的盲区频次
    source_session_ids JSONB        NOT NULL DEFAULT '[]'::jsonb,
    last_asked_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_reviewed_at   TIMESTAMPTZ,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_card_user_domain
    ON knowledge_card (user_id, domain);

CREATE INDEX IF NOT EXISTS idx_user_ask_count
    ON knowledge_card (user_id, ask_count DESC);

CREATE INDEX IF NOT EXISTS idx_user_updated
    ON knowledge_card (user_id, updated_at DESC);

-- pg_trgm GIN 倒排索引：加速关键词检索与模糊容错匹配，消除 ILIKE 全表扫描
CREATE INDEX IF NOT EXISTS idx_card_title_trgm
    ON knowledge_card USING gin (title gin_trgm_ops);

CREATE INDEX IF NOT EXISTS idx_card_summary_trgm
    ON knowledge_card USING gin (summary gin_trgm_ops);

-- 6. RAG 向量切片表（仅对干净知识卡片切片入库）
-- 注：默认 1024 维适配 Qwen text-embedding-v3 / BGE-M3；若使用 OpenAI text-embedding-3-small(1536维) 请同步修改此处维度
CREATE TABLE IF NOT EXISTS knowledge_chunk (
    id          BIGSERIAL    PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES sys_user (id),
    card_id     BIGINT       NOT NULL REFERENCES knowledge_card (id) ON DELETE CASCADE,
    chunk_index INT          NOT NULL,
    chunk_text  TEXT         NOT NULL,
    embedding   VECTOR(1024) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_user_card
    ON knowledge_chunk (user_id, card_id);

CREATE INDEX IF NOT EXISTS idx_chunk_embedding_hnsw
    ON knowledge_chunk USING hnsw (embedding vector_cosine_ops);

-- 7. 每日复盘日报表（1人1天1份，支持 ON CONFLICT 幂等覆盖更新）
CREATE TABLE IF NOT EXISTS daily_review_report (
    id                   BIGSERIAL    PRIMARY KEY,
    user_id              BIGINT       NOT NULL REFERENCES sys_user (id),
    report_date          DATE         NOT NULL,
    total_sessions       INT          NOT NULL DEFAULT 0,
    new_card_count       INT          NOT NULL DEFAULT 0,
    blind_spot_hit_count INT          NOT NULL DEFAULT 0,
    summary_md           TEXT         NOT NULL,
    quiz_json            JSONB        NOT NULL DEFAULT '[]'::jsonb, -- 3道结构化自测题
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_user_report_date UNIQUE (user_id, report_date)
);

-- 初始化 MVP 默认用户（幂等）
INSERT INTO sys_user (id, username, daily_token_limit, status)
VALUES (1, 'ray', 100000, 1)
ON CONFLICT (username) DO NOTHING;

SELECT setval(
    pg_get_serial_sequence('sys_user', 'id'),
    COALESCE((SELECT MAX(id) FROM sys_user), 1),
    true
);
