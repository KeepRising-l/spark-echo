package com.ray.sparkecho.server.card.dto;

import java.util.List;

/**
 * GET /api/cards/domains 返回的知识体系总览。
 */
public record DomainOverview(
        int totalCards,
        int learningCards,
        int masteredCards,
        int dueReviewCards,
        List<DomainStat> domains,
        List<String> allDomains
) {
}
