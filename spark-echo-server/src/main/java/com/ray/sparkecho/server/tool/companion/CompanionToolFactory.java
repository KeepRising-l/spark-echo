package com.ray.sparkecho.server.tool.companion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.agent.tool.ToolRegistry;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.RagSearchService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 前台伴学工具集工厂：按单次请求构建严格只读的 ToolRegistry（2 个内查记忆 + 2 个外查资料）。
 * 通过每次请求传入独立的 userId 与 citedCardIds 集合，避免异步 SSE 线程下的 ThreadLocal 串号问题。
 */
@Component
public class CompanionToolFactory {

    private final RagSearchService ragSearchService;
    private final KnowledgeCardMapper cardMapper;
    private final SparkEchoProperties properties;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;

    public CompanionToolFactory(
            RagSearchService ragSearchService,
            KnowledgeCardMapper cardMapper,
            SparkEchoProperties properties,
            ObjectMapper objectMapper,
            StringRedisTemplate redisTemplate
    ) {
        this.ragSearchService = ragSearchService;
        this.cardMapper = cardMapper;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
    }

    public ToolRegistry createForRequest(Long userId, Set<Long> citedCardIds) {
        List<AgentTool> tools = new ArrayList<>();
        // 内查个人记忆（只读）
        tools.add(new SearchCardsTool(userId, ragSearchService, objectMapper));
        tools.add(new ReadCardTool(userId, cardMapper, objectMapper, citedCardIds));
        // 外查实时资料（只读；web_search 仅在配置了 API Key 时注册，避免未配 Key 阻塞本地运行）
        String searchKey = properties.getWebSearch().getApiKey();
        if (searchKey != null && !searchKey.isBlank()) {
            tools.add(new WebSearchTool(properties.getWebSearch(), objectMapper, redisTemplate));
        }
        tools.add(new FetchUrlTool());
        return new ToolRegistry(tools);
    }
}
