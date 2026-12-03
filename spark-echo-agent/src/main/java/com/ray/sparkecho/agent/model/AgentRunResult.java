package com.ray.sparkecho.agent.model;

import java.util.List;

/**
 * AgentLoop 整次运行的汇总结果。
 */
public record AgentRunResult(
        String finalAnswer,          // 最终呈现给用户的完整回答正文
        List<AgentMessage> messages, // 本次循环结束后沉淀下来的完整消息轨迹（含 SYSTEM/USER/ASSISTANT/TOOL）
        int totalTokens,             // 所有轮次累计消耗的 Token 总数
        int rounds,                  // 实际调用大模型的轮次数
        boolean stoppedByGuard,      // 是否因触发 LoopGuard 熔断而被迫提前终止
        String guardReason           // 触发熔断的具体原因（正常结束时为 null）
) {
}
