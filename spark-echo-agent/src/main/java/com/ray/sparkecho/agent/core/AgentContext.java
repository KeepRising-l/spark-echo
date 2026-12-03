package com.ray.sparkecho.agent.core;

import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.tool.ToolRegistry;

import java.util.List;

/**
 * AgentLoop 运行上下文配置。
 */
public record AgentContext(
        String systemPrompt,
        List<AgentMessage> historyMessages,
        ToolRegistry toolRegistry,
        int maxRounds,
        int maxConsecutiveDuplicates
) {
    // record 紧凑构造器：做空值保护与默认熔断阈值兜底
    public AgentContext {
        historyMessages = historyMessages == null ? List.of() : List.copyOf(historyMessages);
        toolRegistry = toolRegistry == null ? ToolRegistry.empty() : toolRegistry;
        maxRounds = maxRounds <= 0 ? 5 : maxRounds;
        maxConsecutiveDuplicates = maxConsecutiveDuplicates <= 0 ? 2 : maxConsecutiveDuplicates;
    }

    public static AgentContext of(String systemPrompt, List<AgentMessage> history, ToolRegistry tools, int maxRounds) {
        return new AgentContext(systemPrompt, history, tools, maxRounds, 2);
    }
}
