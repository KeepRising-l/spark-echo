package com.ray.sparkecho.server.chat.mapper;

import com.ray.sparkecho.server.chat.entity.ChatMessage;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ChatMessageMapper {

    @Insert("""
            INSERT INTO chat_message (session_id, role, content, tool_name, cited_card_ids, token_usage)
            VALUES (#{sessionId}, #{role}, #{content}, #{toolName}, CAST(#{citedCardIdsJson} AS jsonb), #{tokenUsage})
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ChatMessage message);

    @Select("""
            SELECT id, session_id, role, content, tool_name, cited_card_ids::text AS cited_card_ids_json, token_usage, created_at
            FROM chat_message
            WHERE session_id = #{sessionId}
            ORDER BY created_at ASC, id ASC
            """)
    List<ChatMessage> listBySessionId(@Param("sessionId") Long sessionId);

    @Select("""
            SELECT id, session_id, role, content, tool_name, cited_card_ids::text AS cited_card_ids_json, token_usage, created_at
            FROM (
                SELECT * FROM chat_message
                WHERE session_id = #{sessionId}
                ORDER BY created_at DESC, id DESC
                LIMIT #{limit}
            ) sub
            ORDER BY created_at ASC, id ASC
            """)
    List<ChatMessage> listRecentBySessionId(@Param("sessionId") Long sessionId, @Param("limit") int limit);
}
