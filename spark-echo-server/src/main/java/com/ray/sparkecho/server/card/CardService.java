package com.ray.sparkecho.server.card;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.llm.LlmClient;
import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.server.card.dto.CardPatchRequest;
import com.ray.sparkecho.server.card.dto.DomainOverview;
import com.ray.sparkecho.server.card.dto.DomainStat;
import com.ray.sparkecho.server.card.dto.LegacyClassifyResult;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.common.BizException;
import com.ray.sparkecho.server.rag.RagChunkService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识卡片体系统计、状态流转与存量老卡片一次性归类服务。
 */
@Service
public class CardService {

    private static final Logger log = LoggerFactory.getLogger(CardService.class);

    private final KnowledgeCardMapper cardMapper;
    private final RagChunkService ragChunkService;
    private final LlmClient llmClient;
    private final ObjectMapper objectMapper;

    public CardService(
            KnowledgeCardMapper cardMapper,
            RagChunkService ragChunkService,
            LlmClient llmClient,
            ObjectMapper objectMapper
    ) {
        this.cardMapper = cardMapper;
        this.ragChunkService = ragChunkService;
        this.llmClient = llmClient;
        this.objectMapper = objectMapper;
    }

    public DomainOverview getDomainOverview(Long userId) {
        List<DomainStat> rawStats = cardMapper.countByDomain(userId);
        List<DomainStat> sorted = new ArrayList<>();
        int total = 0;
        int learning = 0;
        int mastered = 0;
        int dueReview = 0;
        if (rawStats != null) {
            for (DomainStat stat : rawStats) {
                String domain = KnowledgeDomains.normalizeDomain(stat.getDomain());
                stat.setDomain(domain);
                sorted.add(stat);
                total += stat.getTotal();
                learning += stat.getLearningCount();
                mastered += stat.getMasteredCount();
                dueReview += stat.getDueReviewCount();
            }
        }
        sorted.sort(Comparator.comparingInt(s -> KnowledgeDomains.domainOrder(s.getDomain())));
        return new DomainOverview(total, learning, mastered, dueReview, sorted, KnowledgeDomains.ALL_DOMAINS);
    }

    public List<KnowledgeCard> listCards(
            Long userId,
            String domain,
            String status,
            boolean dueOnly,
            String sort,
            String keyword,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 200);
        int offset = (safePage - 1) * safeSize;
        String safeKeyword = keyword == null ? "" : keyword.trim();

        String safeDomain = "";
        if (domain != null && !domain.isBlank()) {
            String canonical = KnowledgeDomains.matchCanonicalDomain(domain);
            if (canonical == null) {
                throw new BizException("INVALID_DOMAIN", "不支持的知识体系：" + domain);
            }
            safeDomain = canonical;
        }

        String safeStatus = "";
        if (status != null && !status.isBlank()) {
            String canonicalStatus = KnowledgeDomains.matchMasteryStatus(status);
            if (canonicalStatus == null) {
                throw new BizException("INVALID_STATUS", "掌握状态仅支持 LEARNING 或 MASTERED");
            }
            safeStatus = canonicalStatus;
        }

        return cardMapper.listByUser(userId, safeDomain, safeStatus, dueOnly, sort, safeKeyword, safeSize, offset);
    }

    public KnowledgeCard getCard(Long userId, Long cardId) {
        KnowledgeCard card = cardMapper.findByIdAndUserId(userId, cardId);
        if (card == null) {
            throw new BizException("CARD_NOT_FOUND", "未找到该知识卡片");
        }
        return card;
    }

    /**
     * 更新单张卡片的知识体系或掌握状态（至少传一个字段）。
     */
    public KnowledgeCard patchCard(Long userId, Long cardId, CardPatchRequest request) {
        if (request == null) {
            throw new BizException("INVALID_PARAM", "请提供要修改的 domain 或 masteryStatus");
        }
        KnowledgeCard existing = cardMapper.findByIdAndUserId(userId, cardId);
        if (existing == null) {
            throw new BizException("CARD_NOT_FOUND", "未找到该知识卡片");
        }

        String targetDomain = null;
        if (request.domain() != null && !request.domain().isBlank()) {
            targetDomain = KnowledgeDomains.matchCanonicalDomain(request.domain());
            if (targetDomain == null) {
                throw new BizException("INVALID_DOMAIN", "不支持的知识体系：" + request.domain());
            }
        }

        String targetStatus = null;
        if (request.masteryStatus() != null && !request.masteryStatus().isBlank()) {
            targetStatus = KnowledgeDomains.matchMasteryStatus(request.masteryStatus());
            if (targetStatus == null) {
                throw new BizException("INVALID_STATUS", "掌握状态仅支持 LEARNING 或 MASTERED");
            }
        }

        if (targetDomain == null && targetStatus == null) {
            throw new BizException("INVALID_PARAM", "domain 和 masteryStatus 不能同时为空");
        }

        cardMapper.updateMeta(userId, cardId, targetDomain, targetStatus);
        KnowledgeCard updated = cardMapper.findByIdAndUserId(userId, cardId);

        // 若人工纠偏了知识体系，同步刷新向量切片头部上下文，提升后续 RAG 召回准确度
        if (targetDomain != null && !targetDomain.equals(existing.getDomain()) && updated != null) {
            ragChunkService.reindexCard(
                    userId,
                    updated.getId(),
                    updated.getDomain(),
                    updated.getTitle(),
                    updated.getTagsJson(),
                    updated.getSummary()
            );
        }
        return updated;
    }

    /**
     * 存量老卡片一次性自动归类：批量将 domain='其他' 的历史卡片交由大模型匹配至 13 个受控一级知识体系。
     */
    public LegacyClassifyResult classifyLegacyCards(Long userId, int limit) {
        int safeLimit = Math.min(Math.max(1, limit), 100);
        List<KnowledgeCard> candidates = cardMapper.listLegacyUncategorized(userId, safeLimit);
        if (candidates == null || candidates.isEmpty()) {
            return new LegacyClassifyResult(0, 0, 0, List.of());
        }

        Map<Long, KnowledgeCard> byId = new HashMap<>();
        StringBuilder userPrompt = new StringBuilder();
        userPrompt.append("请将以下知识卡片归类到最匹配的一级知识体系中。\n");
        userPrompt.append("可选知识体系枚举（必须严格原样输出其中之一）：\n");
        userPrompt.append(String.join("、", KnowledgeDomains.ALL_DOMAINS)).append("\n\n");
        userPrompt.append("卡片列表：\n");
        for (KnowledgeCard card : candidates) {
            byId.put(card.getId(), card);
            String snippet = card.getSummary() == null ? "" : card.getSummary().replaceAll("\\s+", " ").trim();
            if (snippet.length() > 140) {
                snippet = snippet.substring(0, 140) + "...";
            }
            userPrompt.append("- id=").append(card.getId())
                    .append(" | title=").append(card.getTitle())
                    .append(" | tags=").append(card.getTagsJson() == null ? "[]" : card.getTagsJson())
                    .append(" | summary=").append(snippet)
                    .append("\n");
        }
        userPrompt.append("\n请严格仅输出 JSON 数组，不要输出任何额外解释，格式示例：[{\"id\":1,\"domain\":\"Spring生态\"}]");

        List<AgentMessage> messages = List.of(
                AgentMessage.system("你是技术知识库分类助手。请严格按给定的 13 个一级知识体系枚举为卡片分类，仅输出合法 JSON 数组。"),
                AgentMessage.user(userPrompt.toString())
        );

        LlmResponse response = llmClient.chatStream(messages, List.of(), delta -> {});
        String rawJson = extractJsonArray(response == null ? "" : response.content());
        JsonNode arrayNode;
        try {
            arrayNode = objectMapper.readTree(rawJson);
        } catch (Exception ex) {
            log.warn("存量卡片归类 JSON 解析失败: raw={}", rawJson, ex);
            throw new BizException("CLASSIFY_PARSE_ERROR", "大模型归类返回格式异常，请稍后重试");
        }
        if (!arrayNode.isArray()) {
            throw new BizException("CLASSIFY_PARSE_ERROR", "大模型归类未返回数组结构");
        }

        int updatedCount = 0;
        int skippedCount = 0;
        List<LegacyClassifyResult.Item> details = new ArrayList<>();
        for (JsonNode item : arrayNode) {
            long id = item.path("id").asLong(-1L);
            KnowledgeCard card = byId.remove(id);
            if (card == null) {
                continue;
            }
            String normalized = KnowledgeDomains.normalizeDomain(item.path("domain").asText(""));
            if (KnowledgeDomains.DEFAULT_DOMAIN.equals(normalized)) {
                skippedCount++;
                continue;
            }
            cardMapper.updateDomain(userId, card.getId(), normalized);
            ragChunkService.reindexCard(
                    userId, card.getId(), normalized, card.getTitle(), card.getTagsJson(), card.getSummary()
            );
            updatedCount++;
            details.add(new LegacyClassifyResult.Item(card.getId(), card.getTitle(), normalized));
        }
        skippedCount += byId.size();

        return new LegacyClassifyResult(candidates.size(), updatedCount, skippedCount, details);
    }

    static String extractJsonArray(String text) {
        if (text == null || text.isBlank()) {
            return "[]";
        }
        String trimmed = text.trim();
        int start = trimmed.indexOf('[');
        int end = trimmed.lastIndexOf(']');
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1);
        }
        return trimmed;
    }
}
