package com.ray.sparkecho.agent.llm;

/**
 * 调用大模型 API 时的运行时异常（保留 HTTP 状态码便于上层区分限流/鉴权/网络故障）。
 */
public class LlmException extends RuntimeException {

    // HTTP 状态码（如 401 鉴权失败、429 限流、503 上游繁忙；网络超时等无 HTTP 响应时为 0）
    private final int statusCode;

    public LlmException(String message, int statusCode) {
        super(message);
        this.statusCode = statusCode;
    }

    public LlmException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int getStatusCode() {
        return statusCode;
    }
}
