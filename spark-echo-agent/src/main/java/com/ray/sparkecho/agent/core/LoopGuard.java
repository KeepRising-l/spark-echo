package com.ray.sparkecho.agent.core;

import com.ray.sparkecho.agent.model.ToolCall;

import java.util.List;
import java.util.Optional;

/**
 * 循环熔断守卫：防止无人值守或弱模型死循环烧干 Token。
 * 提供两道保护：1) 最大轮次限制；2) 连续相同工具调用签名拦截。
 */
public class LoopGuard {

    private final int maxRounds;
    private final int maxConsecutiveDuplicates;
    private String lastBatchSignature;
    private int consecutiveDuplicates;

    public LoopGuard(int maxRounds, int maxConsecutiveDuplicates) {
        if (maxRounds <= 0) {
            throw new IllegalArgumentException("maxRounds 必须大于 0");
        }
        this.maxRounds = maxRounds;
        this.maxConsecutiveDuplicates = Math.max(1, maxConsecutiveDuplicates);
    }

    public boolean canEnterRound(int completedRounds) {
        return completedRounds < maxRounds;
    }

    public int maxRounds() {
        return maxRounds;
    }

    /**
     * 检查本轮工具调用是否与上一轮完全重复；若达到阈值返回熔断原因。
     */
    public Optional<String> checkDuplicateToolCalls(List<ToolCall> toolCalls) {
        // 1.拼接签名，把每个工具的name去掉空格
        StringBuilder sb = new StringBuilder();
        for (ToolCall toolCall : toolCalls) {
            if (!sb.isEmpty()){
                sb.append("|");
            }
            sb.append(toolCall.name()).append(":").append(normalize(toolCall.argumentsJson()));
        }
        String signature = sb.toString();

        if (signature.equals(lastBatchSignature)) {
            consecutiveDuplicates++;
            if (consecutiveDuplicates >= maxConsecutiveDuplicates) {
                return Optional.of("检测到连续重复工具调用，已触发熔断: " + signature);
            }
        } else {
            lastBatchSignature = signature;
            consecutiveDuplicates = 0;
        }
        return Optional.empty();
    }

    private static String normalize(String raw) {
        return raw == null ? "" : raw.replaceAll("\\s+", "");
    }
}
