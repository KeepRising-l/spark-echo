package com.ray.sparkecho.agent.model;

/**
 * AgentLoop 执行过程中实时抛出的事件，供上层按需转为 SSE 推送或日志追踪。
 */
public record AgentEvent(
        Type type,        // 事件类型（文本增量 / 工具开始 / 工具结束 / 熔断停止 / 正常结束）
        String textDelta, // 仅 TEXT_DELTA 时有值，表示本次新吐出的一小段文字
        String toolName,  // 仅 TOOL_CALL_START / TOOL_CALL_END 时有值，表示正在执行的工具名
        String detail,    // 补充信息（工具入参、工具结果摘要、熔断原因等）
        boolean isError   // 是否异常事件（工具执行失败或触发熔断时为 true）
) {
    public enum Type {
        TEXT_DELTA,      // 模型新吐出一段正文，上层直接转 SSE delta 推送
        TOOL_CALL_START, // 即将执行某个工具，上层可转 SSE tool_call 给前端展示状态
        TOOL_CALL_END,   // 工具执行完毕（成功或报错）
        GUARD_STOPPED,   // 触发 LoopGuard 熔断（达到最大轮次或重复空转）
        DONE             // 整次 AgentLoop 正常结束
    }

    public static AgentEvent textDelta(String delta) {
        return new AgentEvent(Type.TEXT_DELTA, delta, null, null, false);
    }

    public static AgentEvent toolCallStart(String toolName, String argumentsJson) {
        return new AgentEvent(Type.TOOL_CALL_START, null, toolName, argumentsJson, false);
    }

    public static AgentEvent toolCallEnd(String toolName, String resultSummary, boolean isError) {
        return new AgentEvent(Type.TOOL_CALL_END, null, toolName, resultSummary, isError);
    }

    public static AgentEvent guardStopped(String reason) {
        return new AgentEvent(Type.GUARD_STOPPED, null, null, reason, true);
    }

    public static AgentEvent done(String detail) {
        return new AgentEvent(Type.DONE, null, null, detail, false);
    }
}
