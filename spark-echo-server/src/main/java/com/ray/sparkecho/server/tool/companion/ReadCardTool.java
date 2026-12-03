package com.ray.sparkecho.server.tool.companion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 前台只读工具 2：按 cardId 精读单张完整历史知识卡片，并记录进本轮 citedCardIds 供前端展示关联盲区。
 */
public class ReadCardTool implements AgentTool {

    private final Long userId;
    private final KnowledgeCardMapper cardMapper;
    private final ObjectMapper objectMapper;
    private final Set<Long> citedCardIds;

    public ReadCardTool(
            Long userId,
            KnowledgeCardMapper cardMapper,
            ObjectMapper objectMapper,
            Set<Long> citedCardIds
    ) {
        this.userId = userId;
        this.cardMapper = cardMapper;
        this.objectMapper = objectMapper;
        this.citedCardIds = citedCardIds;
    }

    @Override
    public String name() {
        return "read_card";
    }

    @Override
    public String description() {
        return "根据 cardId 读取当前用户单张历史知识卡片的完整 Markdown 正文与盲区频次，避免仅靠摘要断章取义。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "cardId", Map.of("type", "integer", "description", "search_cards 返回的卡片 ID")
                ),
                "required", List.of("cardId")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        long cardId = arguments.path("cardId").asLong(-1L);
        if (cardId <= 0) {
            throw new IllegalArgumentException("cardId 必须为正整数");
        }
        KnowledgeCard card = cardMapper.findByIdAndUserId(userId, cardId);
        if (card == null) {
            throw new IllegalArgumentException("未找到 ID=" + cardId + " 的知识卡片");
        }
        // 记录本轮真正被精读引用的卡片，便于流式结束时推送 cited 事件并落库 cited_card_ids
        citedCardIds.add(card.getId());

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cardId", card.getId());
        payload.put("title", card.getTitle());
        payload.put("askCount", card.getAskCount());
        payload.put("tagsJson", card.getTagsJson());
        payload.put("lastAskedAt", card.getLastAskedAt() == null ? "" : card.getLastAskedAt().toString());
        payload.put("summary", card.getSummary());
        return objectMapper.writeValueAsString(payload);
    }
}
