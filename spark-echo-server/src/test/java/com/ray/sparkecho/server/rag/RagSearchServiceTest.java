package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.rag.entity.ChunkSearchHit;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagSearchServiceTest {

    @Test
    void hybridSearchUsesStandardRrfSoDualMatchedCardRanksFirst() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        RagEmbeddingCacheService cacheService = mock(RagEmbeddingCacheService.class);
        RerankClient rerankClient = mock(RerankClient.class);

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(cacheService.get("循环依赖")).thenReturn(Optional.empty());
        when(embeddingClient.embed("循环依赖")).thenReturn(new float[]{0.1f, 0.2f});
        when(rerankClient.isConfigured()).thenReturn(false);

        // 向量榜：#1 是卡 20（仅单路命中），#2 是卡 12（双路命中）
        ChunkSearchHit v1 = chunkHit(20L, "Bean 生命周期", 0.91);
        ChunkSearchHit v2 = chunkHit(12L, "Spring 三级缓存", 0.82);
        when(chunkMapper.searchByVector(eq(1L), eq("[0.1,0.2]"), anyInt())).thenReturn(List.of(v1, v2));

        // 关键词榜：#1 是卡 12，#2 是卡 99
        KnowledgeCard kw1 = card(12L, "Spring 三级缓存", "循环依赖核心原理", 3);
        KnowledgeCard kw2 = card(99L, "构造器循环依赖报错", "构造器注入无法通过三级缓存解决", 1);
        when(cardMapper.searchByKeyword(eq(1L), eq("循环依赖"), anyInt())).thenReturn(List.of(kw1, kw2));

        RagSearchService service = new RagSearchService(
                embeddingClient, chunkMapper, cardMapper, cacheService, rerankClient
        );
        List<CardSummaryHit> hits = service.hybridSearch(1L, "循环依赖", 5);

        assertEquals(3, hits.size());
        // RRF 下：卡 12 = 1/62 + 1/61 ≈ 0.0325（双路登顶），远超单路第1的卡 20（1/61 ≈ 0.0164）
        assertEquals(12L, hits.get(0).cardId());
        assertEquals("HYBRID", hits.get(0).matchSource());
        assertTrue(hits.get(0).score() > 0.95);
        assertEquals(20L, hits.get(1).cardId());
        assertEquals("VECTOR", hits.get(1).matchSource());
        assertEquals(99L, hits.get(2).cardId());
        assertEquals("KEYWORD", hits.get(2).matchSource());

        // 未命中缓存时，必须把刚算出来的向量回写 Redis
        verify(cacheService).put(eq("循环依赖"), any(float[].class));
    }

    @Test
    void hybridSearchUsesRedisVectorCacheAndSkipsEmbeddingApi() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        RagEmbeddingCacheService cacheService = mock(RagEmbeddingCacheService.class);
        RerankClient rerankClient = mock(RerankClient.class);

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(cacheService.get("HNSW")).thenReturn(Optional.of(new float[]{0.5f, 0.5f}));
        when(rerankClient.isConfigured()).thenReturn(false);
        when(chunkMapper.searchByVector(eq(1L), eq("[0.5,0.5]"), anyInt()))
                .thenReturn(List.of(chunkHit(33L, "HNSW 索引", 0.95)));
        when(cardMapper.searchByKeyword(eq(1L), eq("HNSW"), anyInt())).thenReturn(List.of());

        RagSearchService service = new RagSearchService(
                embeddingClient, chunkMapper, cardMapper, cacheService, rerankClient
        );
        List<CardSummaryHit> hits = service.hybridSearch(1L, "HNSW", 3);

        assertEquals(1, hits.size());
        assertEquals(33L, hits.get(0).cardId());
        // 核心校验：命中 Redis 缓存后绝不能再调外部 Embedding API
        verify(embeddingClient, never()).embed(anyString());
    }

    @Test
    void hybridSearchReordersWithOptionalRerankAndFallsBackOnError() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        RagEmbeddingCacheService cacheService = mock(RagEmbeddingCacheService.class);
        RerankClient rerankClient = mock(RerankClient.class);

        when(embeddingClient.isConfigured()).thenReturn(false);
        when(cardMapper.searchByKeyword(eq(1L), eq("锁"), anyInt())).thenReturn(List.of(
                card(1L, "乐观锁 CAS", "版本号控制", 1),
                card(2L, "Redis 分布式锁", "SET NX PX + Lua 解锁", 3)
        ));

        // 1) Rerank 正常时，按精排结果把卡 2 提至第一名
        when(rerankClient.isConfigured()).thenReturn(true);
        when(rerankClient.rerank(eq("锁"), anyList(), eq(2))).thenReturn(List.of(
                new RerankClient.RerankScore(1, 0.96),
                new RerankClient.RerankScore(0, 0.41)
        ));

        RagSearchService service = new RagSearchService(
                embeddingClient, chunkMapper, cardMapper, cacheService, rerankClient
        );
        List<CardSummaryHit> reranked = service.hybridSearch(1L, "锁", 2);
        assertEquals(2L, reranked.get(0).cardId());
        assertEquals(0.96, reranked.get(0).score());

        // 2) Rerank 超时抛异常时，平滑降级回 RRF 粗排顺序（卡 1 在前）
        when(rerankClient.rerank(eq("锁"), anyList(), eq(2))).thenThrow(new IllegalStateException("400ms timeout"));
        List<CardSummaryHit> fallback = service.hybridSearch(1L, "锁", 2);
        assertEquals(1L, fallback.get(0).cardId());
    }

    @Test
    void hybridSearchFallsBackToKeywordWhenEmbeddingFails() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        RagEmbeddingCacheService cacheService = mock(RagEmbeddingCacheService.class);
        RerankClient rerankClient = mock(RerankClient.class);

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(cacheService.get(anyString())).thenReturn(Optional.empty());
        when(embeddingClient.embed(anyString())).thenThrow(new IllegalStateException("timeout"));
        when(rerankClient.isConfigured()).thenReturn(false);
        when(cardMapper.searchByKeyword(eq(1L), eq("HNSW"), anyInt()))
                .thenReturn(List.of(card(7L, "pgvector HNSW 参数", "m 和 ef_construction", 2)));

        RagSearchService service = new RagSearchService(
                embeddingClient, chunkMapper, cardMapper, cacheService, rerankClient
        );
        List<CardSummaryHit> hits = service.hybridSearch(1L, "HNSW", 5);

        assertEquals(1, hits.size());
        assertEquals(7L, hits.get(0).cardId());
        assertEquals("KEYWORD", hits.get(0).matchSource());
    }

    @Test
    void hybridSearchFiltersLowSimilarityVectorNoiseAndFallsBackWhenPgTrgmUnavailable() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        RagEmbeddingCacheService cacheService = mock(RagEmbeddingCacheService.class);
        RerankClient rerankClient = mock(RerankClient.class);

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(cacheService.get("三级缓存")).thenReturn(Optional.of(new float[]{0.3f, 0.7f}));
        when(rerankClient.isConfigured()).thenReturn(false);

        // 向量返回 1 条高分语义卡(0.90) + 1 条低分噪音卡(0.30 < 0.45 应被过滤)
        when(chunkMapper.searchByVector(eq(1L), eq("[0.3,0.7]"), anyInt())).thenReturn(List.of(
                chunkHit(12L, "Spring 循环依赖", 0.90),
                chunkHit(88L, "无关烹饪笔记", 0.30)
        ));
        // 模拟受限库未安装 pg_trgm 导致 searchByKeyword 报错，自动降级调用 searchByKeywordFallback
        when(cardMapper.searchByKeyword(eq(1L), eq("三级缓存"), anyInt()))
                .thenThrow(new RuntimeException("operator does not exist: character varying % unknown"));
        when(cardMapper.searchByKeywordFallback(eq(1L), eq("三级缓存"), anyInt()))
                .thenReturn(List.of(card(99L, "三级缓存源码", "ObjectFactory", 2)));

        RagSearchService service = new RagSearchService(
                embeddingClient, chunkMapper, cardMapper, cacheService, rerankClient
        );
        List<CardSummaryHit> hits = service.hybridSearch(1L, "三级缓存", 5);

        // 卡 88 被低相似度阈值过滤，仅剩卡 12 和降级查到的卡 99
        assertEquals(2, hits.size());
        assertTrue(hits.stream().noneMatch(h -> h.cardId().equals(88L)));
        // 纯语义高分卡(0.90)的展示分应 >= 0.70，确保 ChatService 并行盲区召回不误杀同义提问
        CardSummaryHit semanticHit = hits.stream().filter(h -> h.cardId().equals(12L)).findFirst().orElseThrow();
        assertTrue(semanticHit.score() >= 0.70 && semanticHit.score() < 0.85);
    }

    private static ChunkSearchHit chunkHit(Long cardId, String title, double similarity) {
        ChunkSearchHit hit = new ChunkSearchHit();
        hit.setCardId(cardId);
        hit.setTitle(title);
        hit.setChunkText(title + " 核心切片内容");
        hit.setTagsJson("[\"Java\"]");
        hit.setAskCount(2);
        hit.setSimilarity(similarity);
        return hit;
    }

    private static KnowledgeCard card(Long id, String title, String summary, int askCount) {
        KnowledgeCard c = new KnowledgeCard();
        c.setId(id);
        c.setTitle(title);
        c.setSummary(summary);
        c.setTagsJson("[\"Java\"]");
        c.setAskCount(askCount);
        return c;
    }
}
