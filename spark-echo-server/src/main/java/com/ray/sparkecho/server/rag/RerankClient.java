package com.ray.sparkecho.server.rag;

import java.util.List;

/**
 * 可选 Cross-Encoder 精排客户端抽象（如 BGE-Reranker / GTE-Rerank）。
 * 未配置 API Key 或调用超时时由 RagSearchService 自动降级回 RRF 粗排结果。
 */
public interface RerankClient {

    boolean isConfigured();

    /**
     * 对候选文档列表按与 query 的语义相关性重新打分排序，返回 Top-N 的原下标与精排分。
     */
    List<RerankScore> rerank(String query, List<String> documents, int topN);

    record RerankScore(int index, double relevanceScore) {
    }
}
