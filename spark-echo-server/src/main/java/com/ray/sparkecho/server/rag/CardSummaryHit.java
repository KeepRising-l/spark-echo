package com.ray.sparkecho.server.rag;

/**
 * 混合检索返回给模型的卡片摘要条目（省 Token，按需再调 read_card 精读全文）。
 */
public record CardSummaryHit(
        Long cardId,
        String title,
        String tagsJson,
        int askCount,
        String snippet,
        double score,
        String matchSource // HYBRID / VECTOR / KEYWORD
) {
}
