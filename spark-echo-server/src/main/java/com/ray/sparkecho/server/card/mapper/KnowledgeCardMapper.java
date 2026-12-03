package com.ray.sparkecho.server.card.mapper;

import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface KnowledgeCardMapper {

    @Select("""
            SELECT id, user_id, title, summary, tags::text AS tags_json, ask_count,
                   source_session_ids::text AS source_session_ids_json, last_asked_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId} AND id = #{cardId}
            """)
    KnowledgeCard findByIdAndUserId(@Param("userId") Long userId, @Param("cardId") Long cardId);

    @Select("""
            SELECT id, user_id, title, summary, tags::text AS tags_json, ask_count,
                   source_session_ids::text AS source_session_ids_json, last_asked_at, created_at, updated_at
            FROM knowledge_card
            WHERE user_id = #{userId}
              AND (title ILIKE '%' || #{keyword} || '%' OR summary ILIKE '%' || #{keyword} || '%')
            ORDER BY ask_count DESC, updated_at DESC
            LIMIT #{limit}
            """)
    List<KnowledgeCard> searchByKeyword(
            @Param("userId") Long userId,
            @Param("keyword") String keyword,
            @Param("limit") int limit
    );

    @Select("""
            <script>
            SELECT id, user_id, title, summary, tags::text AS tags_json, ask_count,
                   source_session_ids::text AS source_session_ids_json, last_asked_at, created_at, updated_at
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
