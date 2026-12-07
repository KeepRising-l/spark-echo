package com.ray.sparkecho.server.tool.review;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.card.KnowledgeDomains;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import com.ray.sparkecho.server.rag.RagChunkService;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 后台复盘工具 3：合并命中历史的老盲区卡片（ask_count + 1、重建 pgvector 向量切片、更新来源会话状态）。
 */
public class MergeKnowledgeCardTool implements AgentTool {

    private final Long userId;
    private final KnowledgeCardMapper cardMapper;
    private final ChatSessionMapper sessionMapper;
    private final RagChunkService ragChunkService;
    private final ObjectMapper objectMapper;
    private final ReviewRunStats stats;

    public MergeKnowledgeCardTool(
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
        return "merge_knowledge_card";
    }

    @Override
    public String description() {
        return "查重命中已有同类卡片时调用：把今天的新理解融进老卡片、盲区频次 ask_count + 1 并重建向量切片，不重复建卡。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "cardId", Map.of("type", "integer", "description", "search_similar_cards 命中的已有卡片 ID"),
                        "title", Map.of("type", "string", "description", "更新后的知识点标题（可沿用原标题）"),
                        "domain", Map.of(
                                "type", "string",
                                "enum", KnowledgeDomains.ALL_DOMAINS,
                                "description", "可选：若老卡片原分类为「其他」或不够准确，可顺便归正到准确的一级知识体系"
                        ),
                        "mergedSummary", Map.of("type", "string", "description", "融合旧知识与本次新追问后的完整 Markdown 总结"),
                        "tags", Map.of("type", "array", "items", Map.of("type", "string"), "description", "更新后的标签列表"),
                        "sourceSessionIds", Map.of("type", "array", "items", Map.of("type", "integer"), "description", "本次新增的会话 ID 列表")
                ),
                "required", List.of("cardId", "mergedSummary", "sourceSessionIds")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        long cardId = arguments.path("cardId").asLong(-1L);
        String mergedSummary = arguments.path("mergedSummary").asText("").trim();
        List<Long> newSessionIds = CreateKnowledgeCardTool.readLongList(arguments.path("sourceSessionIds"));

        if (cardId <= 0 || mergedSummary.isEmpty() || newSessionIds.isEmpty()) {
            throw new IllegalArgumentException("cardId、mergedSummary、sourceSessionIds 均为必填");
        }
        KnowledgeCard existing = cardMapper.findByIdAndUserId(userId, cardId);
        if (existing == null) {
            throw new IllegalArgumentException("未找到 ID=" + cardId + " 的历史卡片，请确认 cardId 或改用 create_knowledge_card");
        }

        String title = arguments.path("title").asText("").trim();
        existing.setTitle(title.isEmpty() ? existing.getTitle() : title);
        existing.setSummary(mergedSummary);

        String rawDomain = arguments.path("domain").asText("").trim();
        if (!rawDomain.isEmpty()) {
            existing.setDomain(KnowledgeDomains.normalizeDomain(rawDomain));
        } else if (existing.getDomain() == null || existing.getDomain().isBlank()) {
            existing.setDomain(KnowledgeDomains.DEFAULT_DOMAIN);
        }
        // 老盲区被再次问到，自动重置为待巩固
        existing.setMasteryStatus(KnowledgeDomains.STATUS_LEARNING);

        List<String> newTags = CreateKnowledgeCardTool.readStringList(arguments.path("tags"));
        if (!newTags.isEmpty()) {
            existing.setTagsJson(objectMapper.writeValueAsString(newTags));
        }

        // 合并历史溯源会话 ID 并去重
        Set<Long> mergedSessions = new LinkedHashSet<>();
        if (existing.getSourceSessionIdsJson() != null && !existing.getSourceSessionIdsJson().isBlank()) {
            List<Long> oldIds = objectMapper.readValue(existing.getSourceSessionIdsJson(), new TypeReference<>() {});
            mergedSessions.addAll(oldIds);
        }
        mergedSessions.addAll(newSessionIds);
        existing.setSourceSessionIdsJson(objectMapper.writeValueAsString(mergedSessions));

        cardMapper.updateMergedCard(existing);
        int chunks = ragChunkService.reindexCard(
                userId, existing.getId(), existing.getDomain(), existing.getTitle(), existing.getTagsJson(), existing.getSummary()
        );
        sessionMapper.batchUpdateReviewStatus(userId, newSessionIds, ChatSession.REVIEW_ARCHIVED);
        stats.recordMergedCard(newSessionIds);

        int newAskCount = (existing.getAskCount() == null ? 1 : existing.getAskCount()) + 1;
        return objectMapper.writeValueAsString(Map.of(
                "cardId", existing.getId(),
                "title", existing.getTitle(),
                "domain", existing.getDomain(),
                "masteryStatus", KnowledgeDomains.STATUS_LEARNING,
                "askCount", newAskCount,
                "reindexedChunks", chunks
        ));
    }
}
