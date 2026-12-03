package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagChunkServiceTest {

    @Test
    void splitChunksProducesOverlappingChunksForLongText() {
        String text = "PostgreSQL 结合 pgvector 可以在单库内完成业务数据与向量索引存储。".repeat(20);
        List<String> chunks = RagChunkService.splitChunks(text, 200, 40);

        assertTrue(chunks.size() >= 3);
        for (String c : chunks) {
            assertTrue(c.length() <= 210);
        }
    }

    @Test
    void reindexCardDeletesOldChunksAndInsertsNewVectors() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        SparkEchoProperties props = new SparkEchoProperties();

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(embeddingClient.embed(anyString())).thenReturn(new float[]{0.25f, 0.75f});

        RagChunkService service = new RagChunkService(embeddingClient, chunkMapper, props);
        int written = service.reindexCard(1L, 12L, "Spring 三级缓存", "通过 ObjectFactory 提前暴露早期引用。");

        assertEquals(1, written);
        verify(chunkMapper).deleteByCardId(1L, 12L);
        verify(chunkMapper, times(1)).insert(eq(1L), eq(12L), anyInt(), anyString(), eq("[0.25,0.75]"));
    }
}
