package com.ray.sparkecho.server.review.dto;

import java.time.LocalDate;

/**
 * RabbitMQ 异步复盘队列传输消息体。
 */
public record ReviewMessage(
        Long taskId,
        Long userId,
        LocalDate bizDate,
        String triggerType
) {
}
