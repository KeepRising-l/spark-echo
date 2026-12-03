package com.ray.sparkecho.agent.model;

import java.util.List;

/**
 * Agent 循环内的统一消息模型（覆盖 system / user / assistant / tool 四种角色）。
 */
public record AgentMessage(
        Role role,                // 消息角色（SYSTEM / USER / ASSISTANT / TOOL）
        String content,           // 单条消息正文（多条 AgentMessage 组成的 List 才是完整上下文）
        List<ToolCall> toolCalls, // 仅 ASSISTANT 角色在决定调用工具时有值
        String toolCallId,        // 仅 TOOL 角色有值，用来对应模型发出的某次 ToolCall.id
        String toolName,          // 仅 TOOL 角色记录工具名，方便日志与落库追踪
        boolean isError           // 仅 TOOL 角色使用，true 时自动拼接 [TOOL_ERROR] 前缀回灌模型自纠
) {
    public enum Role {
        SYSTEM, USER, ASSISTANT, TOOL
    }

    public static AgentMessage system(String content) {
        return new AgentMessage(Role.SYSTEM, content, List.of(), null, null, false);
    }

    public static AgentMessage user(String content) {
        return new AgentMessage(Role.USER, content, List.of(), null, null, false);
    }

    public static AgentMessage assistant(String content, List<ToolCall> toolCalls) {
        return new AgentMessage(
                Role.ASSISTANT,
                content == null ? "" : content,
                toolCalls == null ? List.of() : List.copyOf(toolCalls),
                null,
                null,
                false
        );
    }

    public static AgentMessage tool(ToolResult result) {
        String payload = result.isError() ? "[TOOL_ERROR] " + result.content() : result.content();
        return new AgentMessage(
                Role.TOOL,
                payload,
                List.of(),
                result.toolCallId(),
                result.toolName(),
                result.isError()
        );
    }
}
