package com.ray.sparkecho.agent.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.ray.sparkecho.agent.llm.LlmClient;
import com.ray.sparkecho.agent.model.AgentEvent;
import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.AgentRunResult;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.agent.model.ToolCall;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.agent.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentLoopTest {

    @Test
    void directAnswerStreamsTextAndFinishesInOneRound() {
        LlmClient mockLlm = (messages, tools, onDelta) -> {
            onDelta.accept("你好，");
            onDelta.accept("这是流式回答。");
            return new LlmResponse("你好，这是流式回答。", List.of(), "stop", 120);
        };

        List<AgentEvent> events = new ArrayList<>();
        AgentLoop loop = new AgentLoop(mockLlm);
        AgentContext ctx = AgentContext.of("你是伴学助手", List.of(AgentMessage.user("什么是 HNSW？")), ToolRegistry.empty(), 5);

        AgentRunResult result = loop.run(ctx, events::add);

        assertEquals("你好，这是流式回答。", result.finalAnswer());
        assertEquals(1, result.rounds());
        assertEquals(120, result.totalTokens());
        assertFalse(result.stoppedByGuard());
        assertEquals(
                List.of(AgentEvent.Type.TEXT_DELTA, AgentEvent.Type.TEXT_DELTA, AgentEvent.Type.DONE),
                events.stream().map(AgentEvent::type).toList()
        );
    }

    @Test
    void toolCallExecutesAndFeedsResultBackToModel() {
        AgentTool searchTool = simpleTool("search_cards", args ->
                "[{\"cardId\":12,\"title\":\"Spring 三级缓存\",\"askCount\":3}]"
        );

        AtomicInteger callCount = new AtomicInteger();
        LlmClient mockLlm = (messages, tools, onDelta) -> {
            int turn = callCount.incrementAndGet();
            if (turn == 1) {
                return new LlmResponse(
                        "",
                        List.of(new ToolCall("call_1", "search_cards", "{\"query\":\"循环依赖\"}")),
                        "tool_calls",
                        80
                );
            }
            // 第 2 轮必须能看到上一轮回灌的 TOOL 消息
            AgentMessage lastMsg = messages.get(messages.size() - 1);
            assertEquals(AgentMessage.Role.TOOL, lastMsg.role());
            assertTrue(lastMsg.content().contains("Spring 三级缓存"));
            assertFalse(lastMsg.isError());

            onDelta.accept("你之前问过 3 次三级缓存了！");
            return new LlmResponse("你之前问过 3 次三级缓存了！", List.of(), "stop", 150);
        };

        List<AgentEvent> events = new ArrayList<>();
        AgentLoop loop = new AgentLoop(mockLlm);
        AgentContext ctx = AgentContext.of(
                "你是伴学助手",
                List.of(AgentMessage.user("Spring 怎么解决循环依赖？")),
                ToolRegistry.of(searchTool),
                5
        );

        AgentRunResult result = loop.run(ctx, events::add);

        assertEquals(2, result.rounds());
        assertEquals(230, result.totalTokens());
        assertFalse(result.stoppedByGuard());
        assertEquals("你之前问过 3 次三级缓存了！", result.finalAnswer());
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.TOOL_CALL_START && "search_cards".equals(e.toolName())));
        assertTrue(events.stream().anyMatch(e -> e.type() == AgentEvent.Type.TOOL_CALL_END && !e.isError()));
    }

    @Test
    void toolErrorAndMalformedJsonFeedBackForSelfCorrection() {
        AgentTool readCardTool = simpleTool("read_card", args -> {
            long id = args.path("cardId").asLong(-1);
            if (id <= 0) {
                throw new IllegalArgumentException("cardId 必须为正整数");
            }
            return "卡片 #12 正文：二级缓存存放早期引用，三级缓存存放 ObjectFactory。";
        });

        AtomicInteger callCount = new AtomicInteger();
        LlmClient mockLlm = (messages, tools, onDelta) -> {
            int turn = callCount.incrementAndGet();
            if (turn == 1) {
                // 故意传非法 JSON + 非法参数，验证不崩溃且回灌 isError=true
                return new LlmResponse(
                        "",
                        List.of(
                                new ToolCall("call_bad_json", "read_card", "{bad json"),
                                new ToolCall("call_bad_arg", "read_card", "{\"cardId\":-1}")
                        ),
                        "tool_calls",
                        60
                );
            }
            if (turn == 2) {
                long errorCount = messages.stream()
                        .filter(m -> m.role() == AgentMessage.Role.TOOL && m.isError() && m.content().startsWith("[TOOL_ERROR]"))
                        .count();
                assertEquals(2, errorCount);
                // 模型自我纠偏后重新调用
                return new LlmResponse(
                        "",
                        List.of(new ToolCall("call_fixed", "read_card", "{\"cardId\":12}")),
                        "tool_calls",
                        70
                );
            }
            onDelta.accept("已纠偏并读到卡片 #12。");
            return new LlmResponse("已纠偏并读到卡片 #12。", List.of(), "stop", 90);
        };

        AgentLoop loop = new AgentLoop(mockLlm);
        AgentContext ctx = AgentContext.of("system", List.of(AgentMessage.user("读卡片")), ToolRegistry.of(readCardTool), 5);
        AgentRunResult result = loop.run(ctx, null);

        assertFalse(result.stoppedByGuard());
        assertEquals(3, result.rounds());
        assertEquals("已纠偏并读到卡片 #12。", result.finalAnswer());
    }

    @Test
    void loopGuardStopsWhenMaxRoundsReached() {
        AgentTool echoTool = simpleTool("echo", JsonNode::toString);
        AtomicInteger turn = new AtomicInteger();
        LlmClient infiniteLlm = (messages, tools, onDelta) -> {
            int n = turn.incrementAndGet();
            return new LlmResponse(
                    "",
                    List.of(new ToolCall("c_" + n, "echo", "{\"step\":" + n + "}")),
                    "tool_calls",
                    10
            );
        };

        List<AgentEvent> events = new ArrayList<>();
        AgentLoop loop = new AgentLoop(infiniteLlm);
        AgentContext ctx = AgentContext.of("system", List.of(AgentMessage.user("go")), ToolRegistry.of(echoTool), 3);

        AgentRunResult result = loop.run(ctx, events::add);

        assertTrue(result.stoppedByGuard());
        assertEquals(3, result.rounds());
        assertTrue(result.guardReason().contains("最大循环轮次"));
        assertEquals(AgentEvent.Type.GUARD_STOPPED, events.get(events.size() - 1).type());
    }

    @Test
    void loopGuardStopsOnConsecutiveDuplicateToolCalls() {
        AgentTool searchTool = simpleTool("search_cards", args -> "[]");
        LlmClient stuckLlm = (messages, tools, onDelta) -> new LlmResponse(
                "",
                List.of(new ToolCall("dup", "search_cards", "{\"query\": \"same\"}")),
                "tool_calls",
                10
        );

        AgentLoop loop = new AgentLoop(stuckLlm);
        AgentContext ctx = new AgentContext("system", List.of(AgentMessage.user("go")), ToolRegistry.of(searchTool), 8, 2);

        AgentRunResult result = loop.run(ctx, null);

        assertTrue(result.stoppedByGuard());
        assertEquals(3, result.rounds()); // 第1次正常，第2次重复(count=1)，第3次重复(count=2 触发熔断)
        assertTrue(result.guardReason().contains("重复工具调用"));
    }

    private static AgentTool simpleTool(String name, ThrowingFunction fn) {
        return new AgentTool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "test tool " + name;
            }

            @Override
            public Map<String, Object> parametersSchema() {
                return Map.of("type", "object", "properties", Map.of());
            }

            @Override
            public String execute(JsonNode arguments) throws Exception {
                return fn.apply(arguments);
            }
        };
    }

    @FunctionalInterface
    private interface ThrowingFunction {
        String apply(JsonNode node) throws Exception;
    }
}
