package com.ray.sparkecho.server.card.dto;

/**
 * PATCH /api/cards/{id} 请求体：允许单独或同时调整知识体系与掌握状态。
 */
public record CardPatchRequest(
        String domain,
        String masteryStatus
) {
}
