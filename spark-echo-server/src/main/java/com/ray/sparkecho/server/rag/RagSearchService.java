package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.rag.entity.ChunkSearchHit;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 企业级轻量混合检索服务（同时服务前台 search_cards / 并行盲区召回 与后台查重 search_similar_cards）：
 * 1) Redis 短期缓存查询向量，命中省去一次 Embedding HTTP 往返；
 * 2) 路 1：pgvector HNSW 余弦召回并按 cardId 去重；路 2：pg_trgm GIN 倒排关键词召回；
 * 3) 标准 RRF（Reciprocal Rank Fusion, k=60）按两路名次无量纲融合；
 * 4) 可选 Cross-Encoder Rerank 二次精排，未配置或超时自动降级回 RRF 结果。
 */
@Service
public class RagSearchService {

    private static final Logger log = LoggerFactory.getLogger(RagSearchService.class);
    private static final int SNIPPET_MAX_CHARS = 240;
    static final double RRF_K = 60.0;
    private static final double MAX_DUAL_RRF = 2.0 / (RRF_K + 1.0);
    // 过滤低相关向量噪音，避免小知识库中完全无关的卡片霸占向量榜第 1 名
    static final double MIN_VECTOR_SIMILARITY = 0.45;

    private final EmbeddingClient embeddingClient;
    private final KnowledgeChunkMapper chunkMapper;
    private final KnowledgeCardMapper cardMapper;
    private final RagEmbeddingCacheService embeddingCacheService;
    private final RerankClient rerankClient;

    @Autowired
    public RagSearchService(
            EmbeddingClient embeddingClient,
            KnowledgeChunkMapper chunkMapper,
            KnowledgeCardMapper cardMapper,
            RagEmbeddingCacheService embeddingCacheService,
            RerankClient rerankClient
    ) {
        this.embeddingClient = embeddingClient;
        this.chunkMapper = chunkMapper;
        this.cardMapper = cardMapper;
        this.embeddingCacheService = embeddingCacheService;
        this.rerankClient = rerankClient;
    }

    public List<CardSummaryHit> hybridSearch(Long userId, String query, int topK) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        String normalizedQuery = query.trim();
        int safeTopK = Math.min(Math.max(topK, 1), 10);
        int candidateLimit = Math.max(safeTopK * 2, 10);

        Map<Long, CandidateAcc> candidates = new LinkedHashMap<>();

        // 1. 路 1：向量语义召回（先查 Redis Query 向量缓存，未命中再调 Embedding API）
        List<ChunkSearchHit> dedupVectorHits = searchVectorWithCache(userId, normalizedQuery, candidateLimit);
        for (int i = 0; i < dedupVectorHits.size(); i++) {
            ChunkSearchHit hit = dedupVectorHits.get(i);
            int rank = i + 1;
            double rrfDelta = 1.0 / (RRF_K + rank);
            CandidateAcc acc = candidates.computeIfAbsent(hit.getCardId(), id -> new CandidateAcc(
                    hit.getCardId(),
                    hit.getTitle(),
                    hit.getTagsJson(),
                    hit.getAskCount() == null ? 1 : hit.getAskCount(),
                    abbreviate(hit.getChunkText())
            ));
            acc.rrfScore += rrfDelta;
            acc.fromVector = true;
            acc.bestVectorSimilarity = Math.max(acc.bestVectorSimilarity, hit.getSimilarity());
        }

        // 2. 路 2：pg_trgm GIN 关键词倒排召回（若受限库未安装 pg_trgm 自动降级回纯 ILIKE）
        List<KnowledgeCard> keywordHits = searchKeywordWithFallback(userId, normalizedQuery, candidateLimit);
        for (int i = 0; i < keywordHits.size(); i++) {
            KnowledgeCard card = keywordHits.get(i);
            int rank = i + 1;
            double rrfDelta = 1.0 / (RRF_K + rank);
            CandidateAcc acc = candidates.computeIfAbsent(card.getId(), id -> new CandidateAcc(
                    card.getId(),
                    card.getTitle(),
                    card.getTagsJson(),
                    card.getAskCount() == null ? 1 : card.getAskCount(),
                    abbreviate(card.getSummary())
            ));
            acc.rrfScore += rrfDelta;
            acc.fromKeyword = true;
        }

        if (candidates.isEmpty()) {
            return List.of();
        }

        // 3. 标准 RRF 排序，并归一化到 (0, 1.0] 方便上层阈值过滤与展示
        List<CardSummaryHit> rrfRanked = candidates.values().stream()
                .sorted(Comparator.comparingDouble((CandidateAcc a) -> a.rrfScore).reversed()
                        .thenComparing(Comparator.comparingInt((CandidateAcc a) -> a.askCount).reversed()))
                .limit(Math.max(safeTopK * 2, 6))
                .map(acc -> new CardSummaryHit(
                        acc.cardId,
                        acc.title,
                        acc.tagsJson,
                        acc.askCount,
                        acc.snippet,
                        roundScore(computeDisplayScore(acc)),
                        acc.matchSource()
                ))
                .toList();

        // 4. 可选 Cross-Encoder 精排：未配置或异常时自动降级回 RRF Top-K
        if (rerankClient != null && rerankClient.isConfigured() && rrfRanked.size() > 1) {
            try {
                List<String> docs = rrfRanked.stream()
                        .map(c -> c.title() + "\n" + c.snippet())
                        .toList();
                List<RerankClient.RerankScore> reranked = rerankClient.rerank(normalizedQuery, docs, safeTopK);
                if (reranked != null && !reranked.isEmpty()) {
                    List<CardSummaryHit> finalHits = new ArrayList<>(reranked.size());
                    for (RerankClient.RerankScore rs : reranked) {
                        if (rs.index() >= 0 && rs.index() < rrfRanked.size()) {
                            CardSummaryHit base = rrfRanked.get(rs.index());
                            finalHits.add(new CardSummaryHit(
                                    base.cardId(),
                                    base.title(),
                                    base.tagsJson(),
                                    base.askCount(),
                                    base.snippet(),
                                    roundScore(rs.relevanceScore()),
                                    base.matchSource()
                            ));
                        }
                    }
                    if (!finalHits.isEmpty()) {
                        return finalHits;
                    }
                }
            } catch (Exception ex) {
                log.warn("Rerank 精排失败或超时，自动降级回 RRF 结果: {}", ex.getMessage());
            }
        }

        return rrfRanked.stream().limit(safeTopK).toList();
    }

    /**
     * 先查 Redis 向量缓存再查 pgvector，并按 cardId 去重保留每张卡相似度最高的切片（保持向量名次）。
     */
    List<ChunkSearchHit> searchVectorWithCache(Long userId, String normalizedQuery, int candidateLimit) {
        if (!embeddingClient.isConfigured()) {
            return List.of();
        }
        try {
            float[] vector = null;
            if (embeddingCacheService != null) {
                Optional<float[]> cached = embeddingCacheService.get(normalizedQuery);
                if (cached.isPresent()) {
                    vector = cached.get();
                }
            }
            if (vector == null) {
                vector = embeddingClient.embed(normalizedQuery);
                if (embeddingCacheService != null) {
                    embeddingCacheService.put(normalizedQuery, vector);
                }
            }
            List<ChunkSearchHit> rawHits = chunkMapper.searchByVector(userId, toPgVectorLiteral(vector), candidateLimit);
            Map<Long, ChunkSearchHit> dedup = new LinkedHashMap<>();
            for (ChunkSearchHit hit : rawHits) {
                if (hit.getSimilarity() < MIN_VECTOR_SIMILARITY) {
                    continue;
                }
                ChunkSearchHit prev = dedup.get(hit.getCardId());
                if (prev == null || hit.getSimilarity() > prev.getSimilarity()) {
                    dedup.put(hit.getCardId(), hit);
                }
            }
            return new ArrayList<>(dedup.values());
        } catch (Exception ex) {
            log.warn("向量检索失败，自动降级为关键词检索: {}", ex.getMessage());
            return List.of();
        }
    }

    private List<KnowledgeCard> searchKeywordWithFallback(Long userId, String normalizedQuery, int candidateLimit) {
        try {
            return cardMapper.searchByKeyword(userId, normalizedQuery, candidateLimit);
        } catch (Exception ex) {
            log.warn("pg_trgm 关键词检索失败，自动降级为 ILIKE 检索: {}", ex.getMessage());
            return cardMapper.searchByKeywordFallback(userId, normalizedQuery, candidateLimit);
        }
    }

    /**
     * 排序严格遵循纯 RRF；展示/过滤分对纯语义高分同义命中做保底映射（封顶 0.84，始终低于双路 HYBRID），
     * 避免并行盲区召回（阈值 0.70）误杀高质量纯语义同义卡片。
     */
    private static double computeDisplayScore(CandidateAcc acc) {
        double normalizedRrf = Math.min(1.0, acc.rrfScore / MAX_DUAL_RRF);
        if (acc.fromVector && !acc.fromKeyword) {
            double semanticFloor = Math.min(0.84, acc.bestVectorSimilarity * 0.85);
            return Math.max(normalizedRrf, semanticFloor);
        }
        return normalizedRrf;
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

    private static final class CandidateAcc {
        final Long cardId;
        final String title;
        final String tagsJson;
        final int askCount;
        final String snippet;
        double rrfScore;
        double bestVectorSimilarity;
        boolean fromVector;
        boolean fromKeyword;

        CandidateAcc(Long cardId, String title, String tagsJson, int askCount, String snippet) {
            this.cardId = cardId;
            this.title = title;
            this.tagsJson = tagsJson;
            this.askCount = askCount;
            this.snippet = snippet;
        }

        String matchSource() {
            if (fromVector && fromKeyword) {
                return "HYBRID";
            }
            return fromVector ? "VECTOR" : "KEYWORD";
        }
    }
}
