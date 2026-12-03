package com.ray.sparkecho.agent.model;

import java.util.List;

/**
 * 单轮大模型流式调用结束后聚合出的完整响应。
 */
public record LlmResponse(
        String content,           // 本轮模型输出的完整文本（纯调工具时可能为空字符串）
        List<ToolCall> toolCalls, // 本轮模型发起的工具调用列表（无工具调用时为空列表）
        String finishReason,      // 模型结束原因（如 stop 正常结束 / tool_calls 等待工具结果 / length 超长截断）
        int totalTokens           // 本轮消耗的总 Token 数（用于限流扣减与落库统计）
) {
    public LlmResponse {
        content = content == null ? "" : content;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}
