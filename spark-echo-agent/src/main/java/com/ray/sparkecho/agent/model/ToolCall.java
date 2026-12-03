package com.ray.sparkecho.agent.model;

/**
 * 大模型发起的一次工具调用请求。
 */
public record ToolCall(
        String id,            // 本次工具调用的唯一 ID（OpenAI 协议要求，回灌 TOOL 结果时必须原样带回）
        String name,          // 要调用的工具名（对应 AgentTool.name()）
        String argumentsJson  // 模型生成的工具入参 JSON 字符串
) {
}
