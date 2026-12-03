package com.ray.sparkecho.agent.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.llm.LlmClient;
import com.ray.sparkecho.agent.model.AgentEvent;
import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.AgentRunResult;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.agent.model.ToolCall;
import com.ray.sparkecho.agent.model.ToolResult;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.agent.tool.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * SparkEcho 唯一 Agent 循环内核：
 * 单层清晰 while 循环 → 流式调用 LLM → 无工具调用直接收尾 / 有工具调用则执行并回灌结果（含错误自纠）→ LoopGuard 兜底熔断。
 */
public class AgentLoop {

    private static final Logger log = LoggerFactory.getLogger(AgentLoop.class);
    // 仅截断发给外部事件的摘要，模型本身仍接收完整工具输出
    private static final int EVENT_PREVIEW_LIMIT = 200;

    private final LlmClient llmClient;
    private final ObjectMapper objectMapper;

    public AgentLoop(LlmClient llmClient) {
        this(llmClient, new ObjectMapper());
    }

    public AgentLoop(LlmClient llmClient, ObjectMapper objectMapper) {
        this.llmClient = llmClient;
        this.objectMapper = objectMapper;
    }

    public AgentRunResult run(AgentContext context, Consumer<AgentEvent> eventListener) {
        Consumer<AgentEvent> listener = eventListener != null ? eventListener : event -> {};
        LoopGuard guard = new LoopGuard(context.maxRounds(), context.maxConsecutiveDuplicates());
        ToolRegistry registry = context.toolRegistry();
        List<AgentTool> toolDefs = registry.all();

        List<AgentMessage> messages = new ArrayList<>();
        if (context.systemPrompt() != null && !context.systemPrompt().isBlank()) {
            messages.add(AgentMessage.system(context.systemPrompt()));
        }
        messages.addAll(context.historyMessages());

        int rounds = 0;
        int totalTokens = 0;
        String lastAnswer = "";

        while (guard.canEnterRound(rounds)) {
            rounds++;
            LlmResponse response = llmClient.chatStream(
                    messages,
                    toolDefs,
                    delta -> listener.accept(AgentEvent.textDelta(delta))
            );
            totalTokens += response.totalTokens();
            messages.add(AgentMessage.assistant(response.content(), response.toolCalls()));
            if (!response.content().isEmpty()) {
                lastAnswer = response.content();
            }

            // 出口1：无工具调用则直接结束（不能判 lastAnswer，因为模型可能边说话边调工具）
            if (!response.hasToolCalls()) {
                listener.accept(AgentEvent.done("completed"));
                return new AgentRunResult(lastAnswer, List.copyOf(messages), totalTokens, rounds, false, null);
            }

            // 出口2：连续相同参数空转熔断
            Optional<String> duplicateReason = guard.checkDuplicateToolCalls(response.toolCalls());
            if (duplicateReason.isPresent()) {
                String reason = duplicateReason.get();
                log.warn("AgentLoop 触发重复调用熔断: {}", reason);
                listener.accept(AgentEvent.guardStopped(reason));
                return new AgentRunResult(lastAnswer, List.copyOf(messages), totalTokens, rounds, true, reason);
            }

            // 执行工具并将结果（含错误）回灌上下文
            for (ToolCall call : response.toolCalls()) {
                listener.accept(AgentEvent.toolCallStart(call.name(), call.argumentsJson()));
                ToolResult result = executeSingleTool(registry, call);
                messages.add(AgentMessage.tool(result));
                listener.accept(AgentEvent.toolCallEnd(call.name(), preview(result.content()), result.isError()));
            }
        }

        // 出口3：达到最大轮次上限熔断
        String maxRoundReason = "达到最大循环轮次上限(" + guard.maxRounds() + ")，已强制终止";
        log.warn("AgentLoop 触发最大轮次熔断: {}", maxRoundReason);
        listener.accept(AgentEvent.guardStopped(maxRoundReason));
        return new AgentRunResult(lastAnswer, List.copyOf(messages), totalTokens, rounds, true, maxRoundReason);
    }

    // 工具异常或非法 JSON 不抛异常，转为 ToolResult.error 回灌模型自纠
    private ToolResult executeSingleTool(ToolRegistry registry, ToolCall call) {
        Optional<AgentTool> toolOpt = registry.find(call.name());
        if (toolOpt.isEmpty()) {
            return ToolResult.error(call.id(), call.name(), "未找到该工具: " + call.name());
        }
        JsonNode argsNode;
        try {
            String rawArgs = (call.argumentsJson() == null || call.argumentsJson().isBlank()) ? "{}" : call.argumentsJson();
            argsNode = objectMapper.readTree(rawArgs);
        } catch (Exception ex) {
            return ToolResult.error(call.id(), call.name(), "工具参数 JSON 解析失败: " + ex.getMessage());
        }
        try {
            String output = toolOpt.get().execute(argsNode);
            return ToolResult.ok(call.id(), call.name(), output);
        } catch (Exception ex) {
            log.warn("工具 [{}] 执行异常，将作为 isError=true 回灌模型自纠: {}", call.name(), ex.getMessage());
            return ToolResult.error(call.id(), call.name(), "工具执行失败: " + ex.getMessage());
        }
    }

    private static String preview(String text) {
        if (text == null || text.length() <= EVENT_PREVIEW_LIMIT) {
            return text == null ? "" : text;
        }
        return text.substring(0, EVENT_PREVIEW_LIMIT) + "...";
    }
}
