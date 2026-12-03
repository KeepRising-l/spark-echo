package com.ray.sparkecho.server.tool.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;

import java.util.List;
import java.util.Map;

/**
 * 后台复盘工具 4：将无长期沉淀价值的噪音/一次性闲聊会话标为已忽略（review_status=2）。
 */
public class IgnoreSessionsTool implements AgentTool {

    private final Long userId;
    private final ChatSessionMapper sessionMapper;
    private final ObjectMapper objectMapper;
    private final ReviewRunStats stats;

    public IgnoreSessionsTool(
            Long userId,
            ChatSessionMapper sessionMapper,
            ObjectMapper objectMapper,
            ReviewRunStats stats
    ) {
        this.userId = userId;
        this.sessionMapper = sessionMapper;
        this.objectMapper = objectMapper;
        this.stats = stats;
    }

    @Override
    public String name() {
        return "ignore_sessions";
    }

    @Override
    public String description() {
        return "对闲聊、寒暄、一次性拼写纠错等无长期沉淀价值的会话标记为已忽略，避免下次重复扫描。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "sessionIds", Map.of("type", "array", "items", Map.of("type", "integer"), "description", "要忽略的会话 ID 列表"),
                        "reason", Map.of("type", "string", "description", "简短忽略原因")
                ),
                "required", List.of("sessionIds", "reason")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        List<Long> sessionIds = CreateKnowledgeCardTool.readLongList(arguments.path("sessionIds"));
        String reason = arguments.path("reason").asText("无沉淀价值").trim();
        if (sessionIds.isEmpty()) {
            throw new IllegalArgumentException("sessionIds 不能为空");
        }
        sessionMapper.batchUpdateReviewStatus(userId, sessionIds, ChatSession.REVIEW_IGNORED);
        stats.recordIgnored(sessionIds);
        return objectMapper.writeValueAsString(Map.of(
                "ignoredSessionIds", sessionIds,
                "reason", reason
        ));
    }
}
