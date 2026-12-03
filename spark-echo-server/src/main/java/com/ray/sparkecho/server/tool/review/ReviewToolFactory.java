package com.ray.sparkecho.server.tool.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.ToolRegistry;
import com.ray.sparkecho.server.card.mapper.DailyReviewReportMapper;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import com.ray.sparkecho.server.rag.RagChunkService;
import com.ray.sparkecho.server.rag.RagSearchService;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * 后台复盘工具集工厂：只挂载 5 个内部读写工具（不挂联网/抓取工具，控成本与边界）。
 */
@Component
public class ReviewToolFactory {

    private final RagSearchService ragSearchService;
    private final RagChunkService ragChunkService;
    private final KnowledgeCardMapper cardMapper;
    private final ChatSessionMapper sessionMapper;
    private final DailyReviewReportMapper reportMapper;
    private final ObjectMapper objectMapper;

    public ReviewToolFactory(
            RagSearchService ragSearchService,
            RagChunkService ragChunkService,
            KnowledgeCardMapper cardMapper,
            ChatSessionMapper sessionMapper,
            DailyReviewReportMapper reportMapper,
            ObjectMapper objectMapper
    ) {
        this.ragSearchService = ragSearchService;
        this.ragChunkService = ragChunkService;
        this.cardMapper = cardMapper;
        this.sessionMapper = sessionMapper;
        this.reportMapper = reportMapper;
        this.objectMapper = objectMapper;
    }

    public ToolRegistry createForTask(Long userId, LocalDate reportDate, ReviewRunStats stats) {
        return ToolRegistry.of(
                new SearchSimilarCardsTool(userId, ragSearchService, objectMapper),
                new CreateKnowledgeCardTool(userId, cardMapper, sessionMapper, ragChunkService, objectMapper, stats),
                new MergeKnowledgeCardTool(userId, cardMapper, sessionMapper, ragChunkService, objectMapper, stats),
                new IgnoreSessionsTool(userId, sessionMapper, objectMapper, stats),
                new SaveDailyReportTool(userId, reportDate, reportMapper, objectMapper, stats)
        );
    }
}
