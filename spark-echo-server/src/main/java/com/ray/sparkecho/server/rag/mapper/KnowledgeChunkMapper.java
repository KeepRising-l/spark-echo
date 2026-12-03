package com.ray.sparkecho.server.rag.mapper;

import com.ray.sparkecho.server.rag.entity.ChunkSearchHit;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface KnowledgeChunkMapper {

    /**
     * 使用 PostgreSQL pgvector 余弦距离运算符 (<=>) 走 HNSW 索引直接召回 Top-K 切片。
     */
    @Select("""
            SELECT c.id AS card_id,
                   c.title,
                   k.chunk_text,
                   c.tags::text AS tags_json,
                   c.ask_count,
                   1 - (k.embedding <=> CAST(#{vectorLiteral} AS vector)) AS similarity
            FROM knowledge_chunk k
            JOIN knowledge_card c ON c.id = k.card_id
            WHERE k.user_id = #{userId}
            ORDER BY k.embedding <=> CAST(#{vectorLiteral} AS vector) ASC
            LIMIT #{limit}
            """)
    List<ChunkSearchHit> searchByVector(
            @Param("userId") Long userId,
            @Param("vectorLiteral") String vectorLiteral,
            @Param("limit") int limit
    );
}
