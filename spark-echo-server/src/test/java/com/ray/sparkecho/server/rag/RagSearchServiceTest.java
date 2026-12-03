package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.rag.entity.ChunkSearchHit;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RagSearchServiceTest {

    @Test
    void hybridSearchMergesAndBoostsDualMatchedCard() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(embeddingClient.embed("循环依赖")).thenReturn(new float[]{0.1f, 0.2f});

        ChunkSearchHit vectorHit = new ChunkSearchHit();
        vectorHit.setCardId(12L);
        vectorHit.setTitle("Spring 三级缓存");
        vectorHit.setChunkText("通过 ObjectFactory 提前暴露早期引用解决循环依赖");
        vectorHit.setTagsJson("[\"Spring\"]");
        vectorHit.setAskCount(3);
        vectorHit.setSimilarity(0.82);
        when(chunkMapper.searchByVector(eq(1L), eq("[0.1,0.2]"), anyInt())).thenReturn(List.of(vectorHit));

        KnowledgeCard kwCard1 = new KnowledgeCard();
        kwCard1.setId(12L);
        kwCard1.setTitle("Spring 三级缓存");
        kwCard1.setSummary("循环依赖核心原理");
        kwCard1.setAskCount(3);

        KnowledgeCard kwCard2 = new KnowledgeCard();
        kwCard2.setId(99L);
        kwCard2.setTitle("构造器循环依赖报错");
        kwCard2.setSummary("构造器注入无法通过三级缓存解决");
        kwCard2.setAskCount(1);
        when(cardMapper.searchByKeyword(eq(1L), eq("循环依赖"), anyInt())).thenReturn(List.of(kwCard1, kwCard2));

        RagSearchService service = new RagSearchService(embeddingClient, chunkMapper, cardMapper);
        List<CardSummaryHit> hits = service.hybridSearch(1L, "循环依赖", 5);

        assertEquals(2, hits.size());
        assertEquals(12L, hits.get(0).cardId());
        assertEquals("HYBRID", hits.get(0).matchSource());
        assertEquals(0.97, hits.get(0).score());
        assertEquals(99L, hits.get(1).cardId());
        assertEquals("KEYWORD", hits.get(1).matchSource());
    }

    @Test
    void hybridSearchFallsBackToKeywordWhenEmbeddingFails() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(embeddingClient.embed(anyString())).thenThrow(new IllegalStateException("timeout"));

        KnowledgeCard kwCard = new KnowledgeCard();
        kwCard.setId(7L);
        kwCard.setTitle("pgvector HNSW 参数");
        kwCard.setSummary("m 和 ef_construction 控制图索引精度");
        kwCard.setAskCount(2);
        when(cardMapper.searchByKeyword(eq(1L), eq("HNSW"), anyInt())).thenReturn(List.of(kwCard));

        RagSearchService service = new RagSearchService(embeddingClient, chunkMapper, cardMapper);
        List<CardSummaryHit> hits = service.hybridSearch(1L, "HNSW", 5);

        assertEquals(1, hits.size());
        assertEquals(7L, hits.get(0).cardId());
        assertEquals("KEYWORD", hits.get(0).matchSource());
    }
}
