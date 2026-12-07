package com.ray.sparkecho.server.chat.mapper;

import com.ray.sparkecho.server.chat.entity.ChatSession;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface ChatSessionMapper {

    @Insert("""
            INSERT INTO chat_session (user_id, title, selected_text, source_url, review_status)
            VALUES (#{userId}, #{title}, #{selectedText}, #{sourceUrl}, #{reviewStatus})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ChatSession session);

    @Select("""
            SELECT id, user_id, title, selected_text, source_url, review_status, created_at, updated_at
            FROM chat_session
            WHERE id = #{sessionId} AND user_id = #{userId}
            """)
    ChatSession findByIdAndUserId(@Param("sessionId") Long sessionId, @Param("userId") Long userId);

    @Select("""
            <script>
            SELECT id, user_id, title, selected_text, source_url, review_status, created_at, updated_at
            FROM chat_session
            WHERE user_id = #{userId}
            <if test="reviewStatus != null">
              AND review_status = #{reviewStatus}
            </if>
            ORDER BY created_at DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<ChatSession> listByUser(
            @Param("userId") Long userId,
            @Param("reviewStatus") Short reviewStatus,
            @Param("limit") int limit,
            @Param("offset") int offset
    );

    @Update("UPDATE chat_session SET updated_at = NOW() WHERE id = #{sessionId}")
    int touchUpdatedAt(@Param("sessionId") Long sessionId);

    @Select("SELECT DISTINCT user_id FROM chat_session WHERE review_status = 0")
    List<Long> findDistinctPendingUserIds();

    @Select("""
            SELECT id, user_id, title, selected_text, source_url, review_status, created_at, updated_at
            FROM chat_session
            WHERE user_id = #{userId} AND review_status = 0
            ORDER BY created_at ASC
            LIMIT #{limit}
            """)
    List<ChatSession> listPendingByUser(@Param("userId") Long userId, @Param("limit") int limit);

    @Update("""
            <script>
            UPDATE chat_session
            SET review_status = #{status}, updated_at = NOW()
            WHERE user_id = #{userId}
              AND id IN
              <foreach collection="sessionIds" item="sid" open="(" separator="," close=")">
                #{sid}
              </foreach>
            </script>
            """)
    int batchUpdateReviewStatus(
            @Param("userId") Long userId,
            @Param("sessionIds") List<Long> sessionIds,
            @Param("status") short status
    );

    @Delete("DELETE FROM chat_session WHERE id = #{sessionId} AND user_id = #{userId}")
    int deleteByIdAndUserId(@Param("sessionId") Long sessionId, @Param("userId") Long userId);

    @Delete("DELETE FROM chat_session WHERE user_id = #{userId} AND review_status IN (1, 2)")
    int deleteProcessedByUserId(@Param("userId") Long userId);
}
