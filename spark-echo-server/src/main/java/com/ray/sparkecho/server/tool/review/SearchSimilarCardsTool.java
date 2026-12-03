package com.ray.sparkecho.server.tool.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.rag.CardSummaryHit;
import com.ray.sparkecho.server.rag.RagSearchService;

import java.util.List;
import java.util.Map;

/**
 * 后台复盘工具 1：建卡前的语义查重，防止同一知识点换种问法被重复建卡。
 */
public class SearchSimilarCardsTool implements AgentTool {

    private final Long userId;
    private final RagSearchService ragSearchService;
    private final ObjectMapper objectMapper;

    public SearchSimilarCardsTool(Long userId, RagSearchService ragSearchService, ObjectMapper objectMapper) {
        this.userId = userId;
        this.ragSearchService = ragSearchService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "search_similar_cards";
    }

    @Override
    public String description() {
        return "建卡前必须先调用此工具做语义查重，返回用户已有相似卡片的 cardId、标题和相似度分数，决定调用 create_knowledge_card 还是 merge_knowledge_card。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of("type", "string", "description", "候选知识点的核心主题或关键词"),
                        "topK", Map.of("type", "integer", "description", "返回候选条数，默认 5")
                ),
                "required", List.of("query")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        String query = arguments.path("query").asText("").trim();
        if (query.isEmpty()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        int topK = arguments.path("topK").asInt(5);
        List<CardSummaryHit> hits = ragSearchService.hybridSearch(userId, query, topK);
        if (hits.isEmpty()) {
            return "未命中相似历史卡片，可直接新建知识卡片。";
        }
        return objectMapper.writeValueAsString(hits);
    }
}
