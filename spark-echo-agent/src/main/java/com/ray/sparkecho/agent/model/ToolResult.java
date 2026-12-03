package com.ray.sparkecho.agent.model;

/**
 * 工具执行结果；当 isError=true 时会以错误提示回灌给模型，驱动模型自我纠正。
 */
public record ToolResult(
        String toolCallId, // 对应 ToolCall.id，用来把结果和刚才的调用请求配对
        String toolName,   // 被执行的工具名
        String content,    // 工具返回的文本/JSON 内容，或出错时的错误说明
        boolean isError    // 是否执行失败（true 时回灌给模型促使其自纠）
) {

    public static ToolResult ok(String toolCallId, String toolName, String content) {
        return new ToolResult(toolCallId, toolName, content == null ? "" : content, false);
    }

    public static ToolResult error(String toolCallId, String toolName, String errorMessage) {
        return new ToolResult(toolCallId, toolName, errorMessage == null ? "未知工具错误" : errorMessage, true);
    }
}
