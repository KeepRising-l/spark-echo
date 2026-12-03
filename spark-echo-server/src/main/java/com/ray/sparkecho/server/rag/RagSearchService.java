package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.rag.entity.ChunkSearchHit;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 轻量混合检索服务（同时服务前台 search_cards 与后台查重 search_similar_cards）：
 * 1) pgvector 余弦距离 (<=>) 语义召回；
 * 2) PostgreSQL ILIKE 关键词召回；
 * 3) 按 cardId 合并去重，双路同时命中的卡片额外加权；Embedding 未配置或临时失败时自动降级为关键词检索。
 */
@Service
public class RagSearchService {

    private static final Logger log = LoggerFactory.getLogger(RagSearchService.class);
    private static final int SNIPPET_MAX_CHARS = 240;

    private final EmbeddingClient embeddingClient;
    private final KnowledgeChunkMapper chunkMapper;
    private final KnowledgeCardMapper cardMapper;

    public RagSearchService(
            EmbeddingClient embeddingClient,
            KnowledgeChunkMapper chunkMapper,
            KnowledgeCardMapper cardMapper
    ) {
        this.embeddingClient = embeddingClient;
        this.chunkMapper = chunkMapper;
        this.cardMapper = cardMapper;
    }

    public List<CardSummaryHit> hybridSearch(Long userId, String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        int safeTopK = Math.min(Math.max(topK, 1), 10);
        int candidateLimit = safeTopK * 2;
        Map<Long, CardSummaryHit> merged = new LinkedHashMap<>();

        // 1. 语义检索路径（pgvector HNSW 余弦召回：能查到“换了种问法的同义概念”）
        if (embeddingClient.isConfigured()) {
            try {
                // 1.1 先调 Embedding API 把用户 query 变成浮点向量
                float[] vector = embeddingClient.embed(query.trim());
                // 1.2 格式化为 pgvector 要求的 "[0.1,0.2,...]" 字符串，交给 SQL 的 <=> 运算符走 HNSW 索引
                String vectorLiteral = toPgVectorLiteral(vector);
                List<ChunkSearchHit> vectorHits = chunkMapper.searchByVector(userId, vectorLiteral, candidateLimit);
                for (ChunkSearchHit hit : vectorHits) {
                    // 同一张卡片可能有多个切片同时命中，只保留相似度最高的那一条
                    CardSummaryHit existing = merged.get(hit.getCardId());
                    if (existing == null || hit.getSimilarity() > existing.score()) {
                        merged.put(hit.getCardId(), new CardSummaryHit(
                                hit.getCardId(),
                                hit.getTitle(),
                                hit.getTagsJson(),
                                hit.getAskCount() == null ? 1 : hit.getAskCount(),
                                abbreviate(hit.getChunkText()),
                                roundScore(hit.getSimilarity()),
                                "VECTOR"
                        ));
                    }
                }
            } catch (Exception ex) {
                log.warn("向量检索失败，自动降级为关键词检索: {}", ex.getMessage());
            }
        }

        // 2. 关键词检索路径（用 PG ILIKE 兜底精确类名、报错码、专有名词）
        List<KnowledgeCard> keywordHits = cardMapper.searchByKeyword(userId, query.trim(), candidateLimit);
        for (int i = 0; i < keywordHits.size(); i++) {
            KnowledgeCard card = keywordHits.get(i);
            // 按关键词命中排名给一个递减基础分（0.78 -> 0.74 -> ...，最低 0.50）
            double kwScore = Math.max(0.50, 0.78 - i * 0.04);
            CardSummaryHit existing = merged.get(card.getId());
            if (existing != null) {
                // 语义 + 关键词双路都命中了同一张卡：可信度最高，综合分 +0.15（封顶 1.0）并标记为 HYBRID
                double boosted = Math.min(1.0, existing.score() + 0.15);
                merged.put(card.getId(), new CardSummaryHit(
                        existing.cardId(),
                        existing.title(),
                        existing.tagsJson(),
                        existing.askCount(),
                        existing.snippet(),
                        roundScore(boosted),
                        "HYBRID"
                ));
            } else {
                merged.put(card.getId(), new CardSummaryHit(
                        card.getId(),
                        card.getTitle(),
                        card.getTagsJson(),
                        card.getAskCount() == null ? 1 : card.getAskCount(),
                        abbreviate(card.getSummary()),
                        roundScore(kwScore),
                        "KEYWORD"
                ));
            }
        }

        // 3. 按综合分从高到低排序，截断返回 Top-K 卡片摘要
        return merged.values().stream()
                .sorted(Comparator.comparingDouble(CardSummaryHit::score).reversed())
                .limit(safeTopK)
                .toList();
    }

    /**
     * 将 float[] 转为 pgvector 接受的标准字面量格式 "[0.1,0.2,...]"。
     */
    public static String toPgVectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder(vector.length * 10 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= SNIPPET_MAX_CHARS
                ? singleLine
                : singleLine.substring(0, SNIPPET_MAX_CHARS) + "...";
    }

    private static double roundScore(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
