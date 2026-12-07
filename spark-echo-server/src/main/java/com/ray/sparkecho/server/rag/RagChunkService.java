package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.mapper.KnowledgeChunkMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.util.ArrayList;
import java.util.List;

/**
 * 企业级轻量知识卡片切片与 pgvector 原子重建服务：
 * 1) Contextual Chunking：每个切片头部注入 [标题 | 标签] 上下文，防止后半段切片丢主语；
 * 2) 事务外批量调用 embedBatch()，全部成功后在短事务内原子 delete + insert，杜绝占死连接池与失败丢旧索引。
 */
@Service
public class RagChunkService {

    private static final Logger log = LoggerFactory.getLogger(RagChunkService.class);

    private final EmbeddingClient embeddingClient;
    private final KnowledgeChunkMapper chunkMapper;
    private final SparkEchoProperties properties;
    private final TransactionOperations transactionTemplate;

    @Autowired
    public RagChunkService(
            EmbeddingClient embeddingClient,
            KnowledgeChunkMapper chunkMapper,
            SparkEchoProperties properties,
            TransactionOperations transactionTemplate
    ) {
        this.embeddingClient = embeddingClient;
        this.chunkMapper = chunkMapper;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate != null
                ? transactionTemplate
                : TransactionOperations.withoutTransaction();
    }

    public int reindexCard(Long userId, Long cardId, String title, String summary) {
        return reindexCard(userId, cardId, null, title, "[]", summary);
    }

    public int reindexCard(Long userId, Long cardId, String title, String tagsJson, String summary) {
        return reindexCard(userId, cardId, null, title, tagsJson, summary);
    }

    /**
     * 原子重建卡片向量切片：
     * 1) 事务外先切片并一次 HTTP 批量算完所有向量；
     * 2) 全部成功后再开毫秒级短事务 delete 旧切片 + insert 新切片；
     * 3) 若远程 Embedding 失败，不删旧切片，保留旧索引可用。
     */
    public int reindexCard(Long userId, Long cardId, String domain, String title, String tagsJson, String summary) {
        if (!embeddingClient.isConfigured()) {
            log.warn("未配置 Embedding API Key，跳过卡片 #{} 向量写入（仍支持关键词检索）", cardId);
            return 0;
        }

        List<String> chunks = splitChunksWithContext(
                domain,
                title,
                tagsJson,
                summary,
                properties.getReview().getChunkSize(),
                properties.getReview().getChunkOverlap()
        );
        if (chunks.isEmpty()) {
            transactionTemplate.executeWithoutResult(status -> chunkMapper.deleteByCardId(userId, cardId));
            return 0;
        }

        // 严禁把外部 HTTP 放进数据库事务：先在事务外批量计算所有向量
        List<float[]> vectors;
        try {
            vectors = embeddingClient.embedBatch(chunks);
        } catch (Exception ex) {
            log.warn("卡片 #{} 批量向量化失败，保留旧索引不删除: {}", cardId, ex.getMessage());
            return 0;
        }
        if (vectors == null || vectors.size() != chunks.size()) {
            log.warn("卡片 #{} 返回向量数量与切片不匹配，保留旧索引不删除", cardId);
            return 0;
        }

        // 全部向量已在内存中就绪，开启短事务原子替换（删旧 + 写新同成同败）
        transactionTemplate.executeWithoutResult(status -> {
            chunkMapper.deleteByCardId(userId, cardId);
            for (int i = 0; i < chunks.size(); i++) {
                chunkMapper.insert(
                        userId,
                        cardId,
                        i,
                        chunks.get(i),
                        RagSearchService.toPgVectorLiteral(vectors.get(i))
                );
            }
        });
        return chunks.size();
    }

    /**
     * Contextual Chunking（上下文注入滑动窗口切块）：
     * 在每个切片头部注入卡片知识域、标题与标签，并在正文内按自然标点断句 + overlap 重叠防语义断裂。
     */
    static List<String> splitChunksWithContext(
            String title,
            String tagsJson,
            String summary,
            int chunkSize,
            int overlap
    ) {
        return splitChunksWithContext(null, title, tagsJson, summary, chunkSize, overlap);
    }

    static List<String> splitChunksWithContext(
            String domain,
            String title,
            String tagsJson,
            String summary,
            int chunkSize,
            int overlap
    ) {
        String body = summary == null ? "" : summary.trim();
        String safeTitle = title == null ? "" : title.trim();
        if (safeTitle.isEmpty() && body.isEmpty()) {
            return List.of();
        }

        String header = buildContextHeader(domain, safeTitle, tagsJson);
        if (body.isEmpty()) {
            return List.of(header.trim());
        }

        int safeSize = Math.max(120, chunkSize);
        int bodyBudget = Math.max(80, safeSize - header.length());
        int safeOverlap = Math.min(Math.max(0, overlap), bodyBudget / 3);

        if (body.length() <= bodyBudget) {
            return List.of(header + body);
        }

        List<String> result = new ArrayList<>();
        int start = 0;
        while (start < body.length()) {
            int end = Math.min(body.length(), start + bodyBudget);
            if (end < body.length()) {
                int breakPos = findNaturalBreak(body, start + bodyBudget / 2, end);
                if (breakPos > start) {
                    end = breakPos;
                }
            }
            String piece = body.substring(start, end).trim();
            if (!piece.isEmpty()) {
                result.add(header + piece);
            }
            if (end >= body.length()) {
                break;
            }
            start = Math.max(start + 1, end - safeOverlap);
        }
        return result;
    }

    static String buildContextHeader(String title, String tagsJson) {
        return buildContextHeader(null, title, tagsJson);
    }

    static String buildContextHeader(String domain, String title, String tagsJson) {
        String safeDomain = domain == null ? "" : domain.trim();
        String cleanTags = formatTags(tagsJson);
        List<String> parts = new ArrayList<>(3);
        if (!safeDomain.isEmpty()) {
            parts.add("知识域: " + safeDomain);
        }
        if (!title.isEmpty()) {
            parts.add("标题: " + title);
        }
        if (!cleanTags.isEmpty()) {
            parts.add("标签: " + cleanTags);
        }
        if (parts.isEmpty()) {
            return "";
        }
        return "[" + String.join(" | ", parts) + "]\n";
    }

    private static String formatTags(String tagsJson) {
        if (tagsJson == null || tagsJson.isBlank()) {
            return "";
        }
        String stripped = tagsJson.trim()
                .replace("[", "")
                .replace("]", "")
                .replace("\"", "")
                .trim();
        return stripped.replaceAll("\\s*,\\s*", ", ");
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
