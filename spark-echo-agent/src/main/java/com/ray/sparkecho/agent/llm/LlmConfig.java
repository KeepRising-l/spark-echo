package com.ray.sparkecho.agent.llm;

import java.time.Duration;

/**
 * OpenAI 兼容模型客户端配置。
 */
public record LlmConfig(
        String baseUrl,
        String apiKey,
        String model,
        Duration timeout,
        int maxRetries,          // 最大重试次数：遇 HTTP 429 限流 / 5xx / 网络抖动时，首次失败后最多再重试几次（默认 3）
        long initialBackoffMs    // 初始退避等待毫秒数（指数退避基数，默认 500ms：第1次等500ms -> 第2次1000ms -> 第3次2000ms）
) {
    public LlmConfig {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl 不能为空");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model 不能为空");
        }
        timeout = timeout == null ? Duration.ofSeconds(60) : timeout;
        maxRetries = Math.max(0, maxRetries);
        initialBackoffMs = initialBackoffMs <= 0 ? 500L : initialBackoffMs;
    }

    public static LlmConfig of(String baseUrl, String apiKey, String model) {
        return new LlmConfig(baseUrl, apiKey, model, Duration.ofSeconds(60), 3, 500L);
    }
}
