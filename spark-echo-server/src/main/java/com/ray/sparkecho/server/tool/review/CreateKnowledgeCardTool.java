package com.ray.sparkecho.server.tool.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.card.KnowledgeDomains;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import com.ray.sparkecho.server.rag.RagChunkService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 后台复盘工具 2：新建全新知识卡片 + 同步切片写 pgvector + 标记来源会话为已沉淀。
 */
public class CreateKnowledgeCardTool implements AgentTool {

    private final Long userId;
    private final KnowledgeCardMapper cardMapper;
    private final ChatSessionMapper sessionMapper;
    private final RagChunkService ragChunkService;
    private final ObjectMapper objectMapper;
    private final ReviewRunStats stats;

    public CreateKnowledgeCardTool(
            Long userId,
            KnowledgeCardMapper cardMapper,
            ChatSessionMapper sessionMapper,
            RagChunkService ragChunkService,
            ObjectMapper objectMapper,
            ReviewRunStats stats
    ) {
        this.userId = userId;
        this.cardMapper = cardMapper;
        this.sessionMapper = sessionMapper;
        this.ragChunkService = ragChunkService;
        this.objectMapper = objectMapper;
        this.stats = stats;
    }

    @Override
    public String name() {
        return "create_knowledge_card";
    }

    @Override
    public String description() {
        return "确认历史无同类卡片后，提炼沉淀为一张全新的结构化知识卡片并同步建立向量索引，同时把来源会话标为已沉淀。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "title", Map.of("type", "string", "description", "精炼的知识点标题（<= 80字）"),
                        "domain", Map.of(
                                "type", "string",
                                "enum", KnowledgeDomains.ALL_DOMAINS,
                                "description", "所属一级知识体系（必须从固定枚举中选择最匹配的一项）"
                        ),
                        "summary", Map.of("type", "string", "description", "结构化 Markdown 总结（核心原理、易错点、适用场景）"),
                        "tags", Map.of("type", "array", "items", Map.of("type", "string"), "description", "2~4 个技术标签"),
                        "sourceSessionIds", Map.of("type", "array", "items", Map.of("type", "integer"), "description", "涉及的待复盘会话 ID 列表")
                ),
                "required", List.of("title", "domain", "summary", "tags", "sourceSessionIds")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        String title = arguments.path("title").asText("").trim();
        String domain = KnowledgeDomains.normalizeDomain(arguments.path("domain").asText(""));
        String summary = arguments.path("summary").asText("").trim();
        List<String> tags = readStringList(arguments.path("tags"));
        List<Long> sessionIds = readLongList(arguments.path("sourceSessionIds"));

        if (title.isEmpty() || summary.isEmpty()) {
            throw new IllegalArgumentException("title 和 summary 不能为空");
        }
        if (sessionIds.isEmpty()) {
            throw new IllegalArgumentException("sourceSessionIds 不能为空");
        }

        KnowledgeCard card = new KnowledgeCard();
        card.setUserId(userId);
        card.setTitle(title.length() <= 200 ? title : title.substring(0, 200));
        card.setDomain(domain);
        card.setMasteryStatus(KnowledgeDomains.STATUS_LEARNING);
        card.setSummary(summary);
        card.setTagsJson(objectMapper.writeValueAsString(tags));
        card.setAskCount(1);
        card.setSourceSessionIdsJson(objectMapper.writeValueAsString(sessionIds));
        cardMapper.insert(card);

        int chunks = ragChunkService.reindexCard(
                userId, card.getId(), card.getDomain(), card.getTitle(), card.getTagsJson(), card.getSummary()
        );
        sessionMapper.batchUpdateReviewStatus(userId, sessionIds, ChatSession.REVIEW_ARCHIVED);
        stats.recordNewCard(sessionIds);

        return objectMapper.writeValueAsString(Map.of(
                "cardId", card.getId(),
                "title", card.getTitle(),
                "domain", card.getDomain(),
                "masteryStatus", card.getMasteryStatus(),
                "indexedChunks", chunks,
                "archivedSessions", sessionIds
        ));
    }

    static List<String> readStringList(JsonNode node) {
        List<String> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                String v = item.asText("").trim();
                if (!v.isEmpty()) {
                    list.add(v);
                }
            }
        }
        return list;
    }

    static List<Long> readLongList(JsonNode node) {
        List<Long> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                long v = item.asLong(-1L);
                if (v > 0 && !list.contains(v)) {
                    list.add(v);
                }
            }
        }
        return list;
    }
}
