package com.ray.sparkecho.server.tool.companion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.rag.CardSummaryHit;
import com.ray.sparkecho.server.rag.RagSearchService;

import java.util.List;
import java.util.Map;

/**
 * 前台只读工具 1：混合检索个人历史知识卡片摘要（pgvector 语义 + PG 关键词）。
 */
public class SearchCardsTool implements AgentTool {

    private final Long userId;
    private final RagSearchService ragSearchService;
    private final ObjectMapper objectMapper;

    public SearchCardsTool(Long userId, RagSearchService ragSearchService, ObjectMapper objectMapper) {
        this.userId = userId;
        this.ragSearchService = ragSearchService;
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "search_cards";
    }

    @Override
    public String description() {
        return "混合检索当前用户历史沉淀的知识卡片摘要（包含盲区频次 askCount）。"
                + "回答技术概念前优先调用，确认用户以前是否踩过同类坑；若摘要不够详细再调用 read_card 读全文。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of("type", "string", "description", "要检索的知识点关键词或问题描述"),
                        "topK", Map.of("type", "integer", "description", "返回条数，默认 5，最大 10")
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
            return "未检索到相关的历史知识卡片。";
        }
        return objectMapper.writeValueAsString(hits);
    }
}
