package com.ray.sparkecho.server.rag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 启动期幂等补齐 pg_trgm 扩展与 GIN 倒排索引：
 * 解决存量 PostgreSQL 库未重新执行 schema.sql 时，pg_trgm 运算符 (%) 或 word_similarity 不存在的问题；
 * 若当前数据库账号无扩展安装权限，仅记警告不阻断应用启动（检索层自动降级回 ILIKE）。
 */
@Component
public class RagIndexInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RagIndexInitializer.class);

    private final JdbcTemplate jdbcTemplate;

    public RagIndexInitializer(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        ensureKnowledgeCardV2Columns();
        try {
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS pg_trgm");
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_card_title_trgm
                        ON knowledge_card USING gin (title gin_trgm_ops)
                    """);
            jdbcTemplate.execute("""
                    CREATE INDEX IF NOT EXISTS idx_card_summary_trgm
                        ON knowledge_card USING gin (summary gin_trgm_ops)
                    """);
            log.info("RAG pg_trgm 扩展与 GIN 倒排索引检查完成");
        } catch (Exception ex) {
            log.warn("自动初始化 pg_trgm/GIN 索引失败（关键词检索将自动降级为 ILIKE）: {}", ex.getMessage());
        }
    }

    /**
     * V2 幂等表结构补齐：确保存量 PostgreSQL 库自动拥有 domain / mastery_status / last_reviewed_at 字段与联合索引。
     */
    private void ensureKnowledgeCardV2Columns() {
        try {
            jdbcTemplate.execute("ALTER TABLE knowledge_card ADD COLUMN IF NOT EXISTS domain VARCHAR(64) NOT NULL DEFAULT '其他'");
            jdbcTemplate.execute("ALTER TABLE knowledge_card ADD COLUMN IF NOT EXISTS mastery_status VARCHAR(16) NOT NULL DEFAULT 'LEARNING'");
            jdbcTemplate.execute("ALTER TABLE knowledge_card ADD COLUMN IF NOT EXISTS last_reviewed_at TIMESTAMPTZ");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_card_user_domain ON knowledge_card (user_id, domain)");
            log.info("knowledge_card V2 字段（domain / mastery_status / last_reviewed_at）检查完成");
        } catch (Exception ex) {
            Throwable root = ex.getCause() != null ? ex.getCause() : ex;
            log.warn("自动补齐 knowledge_card V2 字段失败（请确认数据库已执行 schema.sql 迁移）: {}", root.getMessage());
        }
    }
}
