package com.ray.sparkecho.server.card.dto;

import java.util.List;

/**
 * 存量老卡片一次性自动归类结果。
 */
public record LegacyClassifyResult(
        int totalCandidates,
        int updatedCount,
        int skippedCount,
        List<Item> details
) {
    public record Item(Long cardId, String title, String domain) {
    }
}
