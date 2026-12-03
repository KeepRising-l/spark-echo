package com.ray.sparkecho.server.review.dto;

import java.time.LocalDate;

/**
 * 手动触发复盘请求体（POST /api/review/trigger）。
 */
public record ReviewTriggerRequest(LocalDate bizDate) {
}
