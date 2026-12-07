package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RagChunkServiceTest {

    @Test
    void splitChunksWithContextInjectsTitleAndTagsIntoEveryOverlappingChunk() {
        String summary = "PostgreSQL 结合 pgvector 可以在单库内完成业务数据与向量索引存储。".repeat(16);
        List<String> chunks = RagChunkService.splitChunksWithContext(
                "PostgreSQL 单库 RAG",
                "[\"PostgreSQL\",\"pgvector\"]",
                summary,
                220,
                40
        );

        assertTrue(chunks.size() >= 3);
        for (String chunk : chunks) {
            assertTrue(chunk.startsWith("[标题: PostgreSQL 单库 RAG | 标签: PostgreSQL, pgvector]\n"),
                    "每个切片都必须携带标题与标签上下文，避免后半段丢主语");
            assertTrue(chunk.length() <= 230);
        }
    }

    @Test
    void reindexCardBatchesEmbeddingOutsideTxThenReplacesAtomically() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        SparkEchoProperties props = new SparkEchoProperties();

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(embeddingClient.embedBatch(anyList())).thenReturn(List.of(new float[]{0.25f, 0.75f}));

        RagChunkService service = new RagChunkService(
                embeddingClient, chunkMapper, props, TransactionOperations.withoutTransaction()
        );
        int written = service.reindexCard(
                1L, 12L, "Spring 三级缓存", "[\"Spring\"]", "通过 ObjectFactory 提前暴露早期引用。"
        );

        assertEquals(1, written);
        // 验证严格顺序：必须先调 embedBatch 算完向量，再删旧切片并写入新切片
        InOrder order = inOrder(embeddingClient, chunkMapper);
        order.verify(embeddingClient).embedBatch(anyList());
        order.verify(chunkMapper).deleteByCardId(1L, 12L);
        order.verify(chunkMapper, times(1)).insert(
                eq(1L), eq(12L), eq(0),
                eq("[标题: Spring 三级缓存 | 标签: Spring]\n通过 ObjectFactory 提前暴露早期引用。"),
                eq("[0.25,0.75]")
        );
    }

    @Test
    void reindexCardPreservesOldChunksWhenBatchEmbeddingFails() {
        EmbeddingClient embeddingClient = mock(EmbeddingClient.class);
        KnowledgeChunkMapper chunkMapper = mock(KnowledgeChunkMapper.class);
        SparkEchoProperties props = new SparkEchoProperties();

        when(embeddingClient.isConfigured()).thenReturn(true);
        when(embeddingClient.embedBatch(anyList())).thenThrow(new IllegalStateException("Embedding API 503"));

        RagChunkService service = new RagChunkService(
                embeddingClient, chunkMapper, props, TransactionOperations.withoutTransaction()
        );
        int written = service.reindexCard(
                1L, 12L, "Spring 三级缓存", "[\"Spring\"]", "新总结内容"
        );

        assertEquals(0, written);
        // 核心容错校验：远端向量化失败时，绝对不能删掉数据库里原有的旧向量切片！
        verify(chunkMapper, never()).deleteByCardId(anyLongOrEq(1L), anyLongOrEq(12L));
        verify(chunkMapper, never()).insert(eq(1L), eq(12L), anyInt(), anyString(), anyString());
    }

    @Test
    void splitChunksWithContextIncludesDomainHeaderWhenPresent() {
        List<String> chunks = RagChunkService.splitChunksWithContext(
                "Java并发与JUC",
                "ReentrantLock 公平锁与非公平锁",
                "[\"AQS\",\"JUC\"]",
                "非公平锁在抢锁时先直接 CAS，减少线程上下文切换。",
                220,
                40
        );

        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).startsWith("[知识域: Java并发与JUC | 标题: ReentrantLock 公平锁与非公平锁 | 标签: AQS, JUC]\n"));
    }

    private static Long anyLongOrEq(Long id) {
        return eq(id);
    }
}
