package com.ray.sparkecho.server.card.mapper;

import com.ray.sparkecho.server.card.dto.DomainStat;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface KnowledgeCardMapper {

    @Insert("""
            INSERT INTO knowledge_card (
                user_id, title, summary, tags, domain, mastery_status, ask_count, source_session_ids
            )
            VALUES (
                #{userId}, #{title}, #{summary}, CAST(#{tagsJson} AS jsonb),
                COALESCE(#{domain}, '其他'), COALESCE(#{masteryStatus}, 'LEARNING'),
                #{askCount}, CAST(#{sourceSessionIdsJson} AS jsonb)
            )
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(KnowledgeCard card);

    @Update("""
            UPDATE knowledge_card
            SET title = #{title},
                summary = #{summary},
                tags = CAST(#{tagsJson} AS jsonb),
                domain = COALESCE(#{domain}, domain),
                mastery_status = 'LEARNING',
                ask_count = ask_count + 1,
                source_session_ids = CAST(#{sourceSessionIdsJson} AS jsonb),
                last_asked_at = NOW(),
                updated_at = NOW()
            WHERE id = #{id} AND user_id = #{userId}
            """)
    int updateMergedCard(KnowledgeCard card);

    @Select("""
            <script>
            SELECT id, user_id, title, summary, tags::text AS tags_json, domain, mastery_status, ask_count,
                   source_session_ids::text AS source_session_ids_json,
                   last_asked_at, last_reviewed_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId}
            <if test="domain != null and domain != ''">
              AND domain = #{domain}
            </if>
            <if test="status != null and status != ''">
              AND mastery_status = #{status}
            </if>
            <if test="dueOnly">
              AND (mastery_status = 'LEARNING' OR last_reviewed_at IS NULL OR last_reviewed_at &lt; NOW() - INTERVAL '7 days')
            </if>
            <if test="keyword != null and keyword != ''">
              AND (title ILIKE '%' || #{keyword} || '%' OR summary ILIKE '%' || #{keyword} || '%')
            </if>
            <choose>
              <when test="sort == 'review'">
                ORDER BY
                  CASE WHEN mastery_status = 'LEARNING' THEN 0 ELSE 1 END ASC,
                  ask_count DESC,
                  CASE WHEN last_reviewed_at IS NULL OR last_reviewed_at &lt; NOW() - INTERVAL '7 days' THEN 0 ELSE 1 END ASC,
                  last_asked_at DESC
              </when>
              <when test="sort == 'ask_count'">
                ORDER BY ask_count DESC, last_asked_at DESC
              </when>
              <otherwise>
                ORDER BY updated_at DESC, id DESC
              </otherwise>
            </choose>
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<KnowledgeCard> listByUser(
            @Param("userId") Long userId,
            @Param("domain") String domain,
            @Param("status") String status,
            @Param("dueOnly") boolean dueOnly,
            @Param("sort") String sort,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Select("""
            SELECT domain,
                   COUNT(*)::int AS total,
                   COUNT(*) FILTER (WHERE mastery_status = 'LEARNING')::int AS learning_count,
                   COUNT(*) FILTER (WHERE mastery_status = 'MASTERED')::int AS mastered_count,
                   COUNT(*) FILTER (
                       WHERE mastery_status = 'LEARNING'
                          OR last_reviewed_at IS NULL
                          OR last_reviewed_at < NOW() - INTERVAL '7 days'
                   )::int AS due_review_count
            FROM knowledge_card
            WHERE user_id = #{userId}
            GROUP BY domain
            """)
    List<DomainStat> countByDomain(@Param("userId") Long userId);

    @Update("""
            <script>
            UPDATE knowledge_card
            SET updated_at = NOW()
            <if test="domain != null and domain != ''">
              , domain = #{domain}
            </if>
            <if test="masteryStatus != null and masteryStatus != ''">
              , mastery_status = #{masteryStatus}
              , last_reviewed_at = NOW()
            </if>
            WHERE id = #{cardId} AND user_id = #{userId}
            </script>
            """)
    int updateMeta(
            @Param("userId") Long userId,
            @Param("cardId") Long cardId,
            @Param("domain") String domain,
            @Param("masteryStatus") String masteryStatus
    );

    @Select("""
            SELECT id, user_id, title, summary, tags::text AS tags_json, domain, mastery_status, ask_count,
                   source_session_ids::text AS source_session_ids_json,
                   last_asked_at, last_reviewed_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId} AND domain = '其他'
            ORDER BY id ASC
            LIMIT #{limit}
            """)
    List<KnowledgeCard> listLegacyUncategorized(@Param("userId") Long userId, @Param("limit") int limit);

    @Update("""
            UPDATE knowledge_card
            SET domain = #{domain}, updated_at = NOW()
            WHERE id = #{cardId} AND user_id = #{userId}
            """)
    int updateDomain(@Param("userId") Long userId, @Param("cardId") Long cardId, @Param("domain") String domain);

    @Select("""
            SELECT id, user_id, title, summary, tags::text AS tags_json, domain, mastery_status, ask_count,
                   source_session_ids::text AS source_session_ids_json,
                   last_asked_at, last_reviewed_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId} AND id = #{cardId}
            """)
    KnowledgeCard findByIdAndUserId(@Param("userId") Long userId, @Param("cardId") Long cardId);

    /**
     * 关键词倒排检索：利用 PostgreSQL pg_trgm GIN 索引兼顾三元组模糊匹配（%）与短词子串命中（ILIKE），
     * 并按 word_similarity 相关性降序排列，避免全表扫描和词序敏感问题。
     */
    @Select("""
            SELECT id, user_id, title, summary, tags::text AS tags_json, domain, mastery_status, ask_count,
                   source_session_ids::text AS source_session_ids_json,
                   last_asked_at, last_reviewed_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId}
              AND (
                title % #{keyword}
                OR summary % #{keyword}
                OR title ILIKE '%' || #{keyword} || '%'
                OR summary ILIKE '%' || #{keyword} || '%'
              )
            ORDER BY GREATEST(word_similarity(#{keyword}, title), word_similarity(#{keyword}, summary)) DESC,
                     ask_count DESC,
                     updated_at DESC
            LIMIT #{limit}
            """)
    List<KnowledgeCard> searchByKeyword(
            @Param("userId") Long userId,
            @Param("keyword") String keyword,
            @Param("limit") int limit
    );

    /**
     * 兜底关键词检索：当受限云数据库未安装 pg_trgm 扩展时自动降级使用纯 ILIKE，确保检索永不报错。
     */
    @Select("""
            SELECT id, user_id, title, summary, tags::text AS tags_json, domain, mastery_status, ask_count,
                   source_session_ids::text AS source_session_ids_json,
                   last_asked_at, last_reviewed_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId}
              AND (title ILIKE '%' || #{keyword} || '%' OR summary ILIKE '%' || #{keyword} || '%')
            ORDER BY ask_count DESC, updated_at DESC
            LIMIT #{limit}
            """)
    List<KnowledgeCard> searchByKeywordFallback(
            @Param("userId") Long userId,
            @Param("keyword") String keyword,
            @Param("limit") int limit
    );

    @Select("""
            <script>
            SELECT id, user_id, title, summary, tags::text AS tags_json, domain, mastery_status, ask_count,
                   source_session_ids::text AS source_session_ids_json,
                   last_asked_at, last_reviewed_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId}
              AND id IN
              <foreach collection="ids" item="id" open="(" separator="," close=")">
                #{id}
              </foreach>
            </script>
            """)
    List<KnowledgeCard> findByIds(@Param("userId") Long userId, @Param("ids") List<Long> ids);
}
