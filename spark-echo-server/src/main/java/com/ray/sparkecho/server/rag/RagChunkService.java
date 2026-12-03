package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 知识卡片切片与 pgvector 向量写入服务（仅对后台清洗后的干净卡片建索引）。
 */
@Service
public class RagChunkService {

    private static final Logger log = LoggerFactory.getLogger(RagChunkService.class);

    private final EmbeddingClient embeddingClient;
    private final KnowledgeChunkMapper chunkMapper;
    private final SparkEchoProperties properties;

    public RagChunkService(
            EmbeddingClient embeddingClient,
            KnowledgeChunkMapper chunkMapper,
            SparkEchoProperties properties
    ) {
        this.embeddingClient = embeddingClient;
        this.chunkMapper = chunkMapper;
        this.properties = properties;
    }

    /**
     * 先删旧切片再切片向量化写入，适配新建卡片与老盲区卡片合并更新两种场景。
     */
    public int reindexCard(Long userId, Long cardId, String title, String summary) {
        chunkMapper.deleteByCardId(userId, cardId);
        if (!embeddingClient.isConfigured()) {
            log.warn("未配置 Embedding API Key，跳过卡片 #{} 向量写入（仍支持关键词检索）", cardId);
            return 0;
        }

        String fullText = (title == null ? "" : title.trim()) + "\n" + (summary == null ? "" : summary.trim());
        List<String> chunks = splitChunks(
                fullText.trim(),
                properties.getReview().getChunkSize(),
                properties.getReview().getChunkOverlap()
        );
        int written = 0;
        for (int i = 0; i < chunks.size(); i++) {
            String chunkText = chunks.get(i);
            try {
                float[] vector = embeddingClient.embed(chunkText);
                chunkMapper.insert(userId, cardId, i, chunkText, RagSearchService.toPgVectorLiteral(vector));
                written++;
            } catch (Exception ex) {
                log.warn("卡片 #{} 第 {} 个切片向量化失败: {}", cardId, i, ex.getMessage());
            }
        }
        return written;
    }

    /**
     * 滑动窗口切块，尽量在换行或句号处断开，避免把一句话拦腰截断。
     */
    static List<String> splitChunks(String text, int chunkSize, int overlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        int safeSize = Math.max(100, chunkSize);
        int safeOverlap = Math.min(Math.max(0, overlap), safeSize / 3);
        if (text.length() <= safeSize) {
            return List.of(text);
        }

        List<String> result = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + safeSize);
            if (end < text.length()) {
                int breakPos = findNaturalBreak(text, start + safeSize / 2, end);
                if (breakPos > start) {
                    end = breakPos;
                }
            }
            String piece = text.substring(start, end).trim();
            if (!piece.isEmpty()) {
                result.add(piece);
            }
            if (end >= text.length()) {
                break;
            }
            start = Math.max(start + 1, end - safeOverlap);
        }
        return result;
    }

    private static int findNaturalBreak(String text, int minPos, int maxPos) {
        for (int i = maxPos; i >= minPos; i--) {
            char c = text.charAt(i - 1);
            if (c == '\n' || c == '。' || c == '.' || c == '；' || c == ';') {
                return i;
            }
        }
        return maxPos;
    }
}
