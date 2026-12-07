package com.ray.sparkecho.server.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.core.AgentContext;
import com.ray.sparkecho.agent.core.AgentLoop;
import com.ray.sparkecho.agent.llm.LlmException;
import com.ray.sparkecho.agent.model.AgentEvent;
import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.AgentRunResult;
import com.ray.sparkecho.agent.tool.ToolRegistry;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.chat.dto.ChatStreamRequest;
import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.chat.mapper.ChatMessageMapper;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import com.ray.sparkecho.server.common.BizException;
import com.ray.sparkecho.server.common.mapper.SysUserMapper;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.CardSummaryHit;
import com.ray.sparkecho.server.rag.RagSearchService;
import com.ray.sparkecho.server.tool.companion.CompanionToolFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 前台划词伴学核心编排服务：
 * 1) 校验每日 Token 限流；
 * 2) 创建/复用草稿会话并落库 USER 消息；
 * 3) 推送结构化 SSE 事件流（meta / tool_call / delta / cited / done / error）；
 * 4) 复用唯一 AgentLoop 内核 + 挂载只读 4 工具集；
 * 5) 落库 ASSISTANT 消息（含 cited_card_ids 与 token_usage）并更新 Redis 计数/缓存。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);
    private static final int DEFAULT_DAILY_TOKEN_LIMIT = 100_000;
    private static final long SSE_TIMEOUT_MS = 120_000L;
    private static final double PARALLEL_RECALL_MIN_SCORE = 0.70;
    private static final long PARALLEL_RECALL_WAIT_MS = 300L;

    // 默认极速伴学 Prompt：取消强制先调 search_cards，首轮直接流式作答，老盲区由后台异步并行关联
    private static final String FAST_COMPANION_SYSTEM_PROMPT = """
            你是 SparkEcho（星火回声）前台划词伴学助手，面向研发与技术学习者提供精准、简洁、直击本质的解答。
            工具使用守则：
            1. 优先直接基于用户问题与划选原文快速、清晰地流式作答，不要在回答前主动调用 search_cards（系统会在后台异步并行关联用户的历史盲区卡片）。
            2. 仅当用户明确追问历史记录/老盲区，或涉及最新版本特性、实时文档、冷门报错排查、划选太短需要抓取来源链接时，才按需调用工具。
            3. 回答结构清晰、用大白话讲透核心机制和易错点，不要堆砌空话。
            """;

    // 显式串讲模式 Prompt：用户明确要求查老盲区或点击「串讲历史盲区」时使用
    private static final String EXPLICIT_MEMORY_SYSTEM_PROMPT = """
            你是 SparkEcho（星火回声）前台划词伴学助手，面向研发与技术学习者提供精准、简洁、直击本质的解答。
            用户本次明确希望检索并串讲个人历史盲区卡片：
            1. 先调用 search_cards 检查历史知识卡片；命中高相关卡片时可再调 read_card 读取全文，在回答中主动点出“你之前踩过这个坑（已问过 N 次）”并把新旧知识串起来讲。
            2. 若未命中历史卡片，直接清晰解答当前问题即可。
            """;

    // 纯翻译极速 Prompt：零工具直出，不废话、不沉淀知识卡片
    private static final String TRANSLATION_SYSTEM_PROMPT = """
            你是精准的技术文档翻译助手。请将用户划选或提供的外文内容准确、自然、流畅地翻译为简体中文。
            要求：直接给出中文译文；仅在出现关键技术术语或容易误解的表达时，在译文后用 1~2 条简短要点补充注释，不要展开长篇科普。
            """;

    private final AgentLoop agentLoop;
    private final CompanionToolFactory companionToolFactory;
    private final RagSearchService ragSearchService;
    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final KnowledgeCardMapper cardMapper;
    private final SysUserMapper userMapper;
    private final ChatRedisService chatRedisService;
    private final SparkEchoProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService chatSseExecutor;

    public ChatService(
            AgentLoop agentLoop,
            CompanionToolFactory companionToolFactory,
            RagSearchService ragSearchService,
            ChatSessionMapper sessionMapper,
            ChatMessageMapper messageMapper,
            KnowledgeCardMapper cardMapper,
            SysUserMapper userMapper,
            ChatRedisService chatRedisService,
            SparkEchoProperties properties,
            ObjectMapper objectMapper,
            @Qualifier("chatSseExecutor") ExecutorService chatSseExecutor
    ) {
        this.agentLoop = agentLoop;
        this.companionToolFactory = companionToolFactory;
        this.ragSearchService = ragSearchService;
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.cardMapper = cardMapper;
        this.userMapper = userMapper;
        this.chatRedisService = chatRedisService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.chatSseExecutor = chatSseExecutor;
    }

    // 立即返回 SseEmitter 释放 Web 线程，耗时对话丢入独立线程池异步推送
    public SseEmitter streamChat(Long userId, ChatStreamRequest request) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        chatSseExecutor.execute(() -> executeStream(userId, request, emitter));
        return emitter;
    }

    /**
     * 核心流式执行逻辑（拆出包级可见方法，便于单元测试同步验证全流程）。
     */
    void executeStream(Long userId, ChatStreamRequest request, SseEmitter emitter) {
        try {
            // 1. 每日 Token 限流校验
            Integer dbLimit = userMapper.findDailyTokenLimit(userId);
            int dailyLimit = dbLimit == null ? DEFAULT_DAILY_TOKEN_LIMIT : dbLimit;
            if (chatRedisService.isDailyTokenLimitExceeded(userId, dailyLimit)) {
                sendEvent(emitter, "error", Map.of("code", "DAILY_TOKEN_LIMIT", "message", "今日 Token 额度已用完"));
                emitter.complete();
                return;
            }

            // 2. 意图分流（纯翻译不查库且默认不沉淀卡片；若同会话后续追问技术原理则自动恢复待复盘）
            boolean isNewSession = request.sessionId() == null;
            boolean pureTranslation = ChatIntentClassifier.isPureTranslation(request.selectedText(), request.question());
            boolean explicitMemory = !pureTranslation && ChatIntentClassifier.isExplicitMemoryQuery(request.question());
            ChatSession session = resolveOrCreateSession(userId, request, pureTranslation);

            // 3. 落库 USER 消息，并首包推送 meta 事件把 sessionId 给前端保存
            String userPrompt = formatUserPrompt(request, isNewSession);
            ChatMessage userMsg = new ChatMessage();
            userMsg.setSessionId(session.getId());
            userMsg.setRole("USER");
            userMsg.setContent(userPrompt);
            userMsg.setCitedCardIdsJson("[]");
            userMsg.setTokenUsage(0);
            messageMapper.insert(userMsg);

            sendEvent(emitter, "meta", Map.of("sessionId", session.getId()));

            // 4. 首次简短划词或纯翻译先查 Redis 高频缓存，命中直接秒回省 Token
            boolean cacheEligible = isHotCacheEligible(isNewSession, pureTranslation, request);
            if (cacheEligible) {
                Optional<String> cached = chatRedisService.getHotAnswer(request.selectedText(), request.question());
                if (cached.isPresent()) {
                    String answer = cached.get();
                    sendEvent(emitter, "delta", Map.of("content", answer));
                    ChatMessage saved = saveAssistantMessage(session.getId(), answer, List.of(), 0);
                    Map<String, Object> cachedDone = new LinkedHashMap<>();
                    cachedDone.put("messageId", saved.getId());
                    cachedDone.put("tokenUsage", 0);
                    cachedDone.put("cached", true);
                    cachedDone.put("translationOnly", pureTranslation);
                    sendEvent(emitter, "done", cachedDone);
                    emitter.complete();
                    return;
                }
            }

            // 5. 拉取当前会话最近历史消息，并按意图装配工具集与异步并行盲区召回
            List<ChatMessage> recentDbMsgs = messageMapper.listRecentBySessionId(
                    session.getId(),
                    Math.max(2, properties.getChat().getHistoryLimit())
            );
            List<AgentMessage> history = toAgentHistory(recentDbMsgs);
            Set<Long> citedCardIds = new LinkedHashSet<>();

            // 方案 B：常规首轮伴学异步并行检索历史盲区，0 阻塞主回答首字输出；纯翻译直接跳过检索
            CompletableFuture<List<CardSummaryHit>> parallelRecallFuture = null;
            if (isNewSession && !pureTranslation && !explicitMemory) {
                String recallQuery = buildRecallQuery(request.selectedText(), request.question());
                if (!recallQuery.isEmpty()) {
                    parallelRecallFuture = CompletableFuture.supplyAsync(() -> {
                        try {
                            return ragSearchService.hybridSearch(userId, recallQuery, 3);
                        } catch (Exception ex) {
                            log.debug("并行盲区召回失败，静默忽略: {}", ex.getMessage());
                            return List.of();
                        }
                    }, chatSseExecutor);
                }
            }

            ToolRegistry tools = pureTranslation
                    ? ToolRegistry.empty()
                    : companionToolFactory.createForRequest(userId, citedCardIds);
            String systemPrompt = pureTranslation
                    ? TRANSLATION_SYSTEM_PROMPT
                    : (explicitMemory ? EXPLICIT_MEMORY_SYSTEM_PROMPT : FAST_COMPANION_SYSTEM_PROMPT);
            int maxRounds = pureTranslation ? 1 : properties.getChat().getMaxRounds();

            AgentContext context = AgentContext.of(systemPrompt, history, tools, maxRounds);

            // 6. 启动唯一 AgentLoop 内核，将内核事件实时转换为结构化 SSE 推送给前端
            AgentRunResult runResult = agentLoop.run(context, event -> forwardAgentEvent(emitter, event));

            // 7. 合并工具精读卡片与异步并行召回的高分盲区卡片，推送 cited 事件供前端底部展示
            if (parallelRecallFuture != null) {
                List<CardSummaryHit> parallelHits = awaitParallelRecall(parallelRecallFuture);
                for (CardSummaryHit hit : parallelHits) {
                    if (hit.score() >= PARALLEL_RECALL_MIN_SCORE && hit.cardId() != null) {
                        citedCardIds.add(hit.cardId());
                    }
                }
            }
            List<Long> citedList = List.copyOf(citedCardIds);
            if (!citedList.isEmpty()) {
                List<KnowledgeCard> cards = cardMapper.findByIds(userId, citedList);
                List<Map<String, Object>> cardViews = cards.stream()
                        .map(c -> Map.<String, Object>of(
                                "id", c.getId(),
                                "title", c.getTitle(),
                                "askCount", c.getAskCount() == null ? 1 : c.getAskCount()
                        ))
                        .toList();
                if (!cardViews.isEmpty()) {
                    sendEvent(emitter, "cited", Map.of("cards", cardViews));
                }
            }

            // 8. 落库 ASSISTANT 消息 + 累加 Redis 每日 Token + 写入高频缓存
            ChatMessage assistantMsg = saveAssistantMessage(
                    session.getId(),
                    runResult.finalAnswer(),
                    citedList,
                    runResult.totalTokens()
            );
            chatRedisService.addTokenUsage(userId, runResult.totalTokens());
            if (cacheEligible && citedList.isEmpty() && !runResult.stoppedByGuard()) {
                chatRedisService.putHotAnswer(request.selectedText(), request.question(), runResult.finalAnswer());
            }

            // 9. 推送结束事件并关闭 SSE 连接
            Map<String, Object> donePayload = new LinkedHashMap<>();
            donePayload.put("messageId", assistantMsg.getId());
            donePayload.put("tokenUsage", runResult.totalTokens());
            donePayload.put("rounds", runResult.rounds());
            donePayload.put("stoppedByGuard", runResult.stoppedByGuard());
            donePayload.put("translationOnly", pureTranslation);
            sendEvent(emitter, "done", donePayload);
            emitter.complete();
        } catch (BizException ex) {
            sendErrorAndComplete(emitter, ex.getCode(), ex.getMessage());
        } catch (LlmException ex) {
            log.error("前台划词调用大模型失败: HTTP {}", ex.getStatusCode(), ex);
            sendErrorAndComplete(emitter, "LLM_ERROR", "大模型服务调用失败: " + ex.getMessage());
        } catch (Exception ex) {
            log.error("前台划词伴学处理异常", ex);
            sendErrorAndComplete(emitter, "INTERNAL_ERROR", "伴学服务暂时不可用");
        }
    }

    public List<ChatSession> listSessions(Long userId, Short reviewStatus, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 50);
        int offset = (safePage - 1) * safeSize;
        return sessionMapper.listByUser(userId, reviewStatus, safeSize, offset);
    }

    public List<ChatMessage> listMessages(Long userId, Long sessionId) {
        ChatSession session = sessionMapper.findByIdAndUserId(sessionId, userId);
        if (session == null) {
            throw new BizException("SESSION_NOT_FOUND", "未找到该划词会话");
        }
        return messageMapper.listBySessionId(sessionId);
    }

    /**
     * 删除单条历史草稿会话（chat_message 级联删除，成品区 knowledge_card 不受影响）。
     */
    public void deleteSession(Long userId, Long sessionId) {
        int deleted = sessionMapper.deleteByIdAndUserId(sessionId, userId);
        if (deleted == 0) {
            throw new BizException("SESSION_NOT_FOUND", "未找到该划词会话");
        }
    }

    /**
     * 一键清理所有已沉淀(1)或已忽略(2)的草稿会话，自动保留待复盘(0)会话。
     */
    public int deleteProcessedSessions(Long userId) {
        return sessionMapper.deleteProcessedByUserId(userId);
    }

    private ChatSession resolveOrCreateSession(Long userId, ChatStreamRequest request, boolean pureTranslation) {
        if (request.sessionId() != null) {
            ChatSession existing = sessionMapper.findByIdAndUserId(request.sessionId(), userId);
            if (existing == null) {
                throw new BizException("SESSION_NOT_FOUND", "会话不存在或无权访问");
            }
            // 用户先翻译、后在同一会话里追问技术原理时，自动恢复为待复盘
            if (!pureTranslation
                    && existing.getReviewStatus() != null
                    && existing.getReviewStatus() == ChatSession.REVIEW_IGNORED) {
                sessionMapper.batchUpdateReviewStatus(userId, List.of(existing.getId()), ChatSession.REVIEW_PENDING);
                existing.setReviewStatus(ChatSession.REVIEW_PENDING);
            } else {
                sessionMapper.touchUpdatedAt(existing.getId());
            }
            return existing;
        }
        ChatSession session = new ChatSession();
        session.setUserId(userId);
        session.setTitle(buildTitle(request.question(), request.selectedText()));
        session.setSelectedText(safeTrim(request.selectedText()));
        session.setSourceUrl(safeTrim(request.sourceUrl()));
        session.setReviewStatus(pureTranslation ? ChatSession.REVIEW_IGNORED : ChatSession.REVIEW_PENDING);
        sessionMapper.insert(session);
        return session;
    }

    private List<CardSummaryHit> awaitParallelRecall(CompletableFuture<List<CardSummaryHit>> future) {
        try {
            List<CardSummaryHit> hits = future.get(PARALLEL_RECALL_WAIT_MS, TimeUnit.MILLISECONDS);
            return hits == null ? List.of() : hits;
        } catch (Exception ex) {
            future.cancel(true);
            log.debug("并行盲区召回超时或中断，已跳过不阻塞结束事件: {}", ex.getMessage());
            return List.of();
        }
    }

    private static String buildRecallQuery(String selectedText, String question) {
        String s = safeTrim(selectedText);
        String q = safeTrim(question);
        String combined = s.isEmpty() ? q : (q.isEmpty() ? s : s + " " + q);
        String compact = combined.replaceAll("\\s+", " ").trim();
        return compact.length() <= 200 ? compact : compact.substring(0, 200);
    }

    private ChatMessage saveAssistantMessage(Long sessionId, String answer, List<Long> citedCardIds, int tokenUsage)
            throws Exception {
        ChatMessage msg = new ChatMessage();
        msg.setSessionId(sessionId);
        msg.setRole("ASSISTANT");
        msg.setContent(answer == null ? "" : answer);
        msg.setCitedCardIdsJson(objectMapper.writeValueAsString(citedCardIds));
        msg.setTokenUsage(tokenUsage);
        messageMapper.insert(msg);
        return msg;
    }

    private void forwardAgentEvent(SseEmitter emitter, AgentEvent event) {
        switch (event.type()) {
            case TEXT_DELTA -> sendEvent(emitter, "delta", Map.of("content", event.textDelta()));
            case TOOL_CALL_START -> sendEvent(emitter, "tool_call", Map.of(
                    "tool", event.toolName(),
                    "status", "running",
                    "message", friendlyToolStatus(event.toolName())
            ));
            case TOOL_CALL_END -> sendEvent(emitter, "tool_call", Map.of(
                    "tool", event.toolName(),
                    "status", event.isError() ? "error" : "done"
            ));
            case GUARD_STOPPED -> sendEvent(emitter, "tool_call", Map.of(
                    "tool", "loop_guard",
                    "status", "stopped",
                    "message", event.detail() == null ? "已触发保护熔断" : event.detail()
            ));
            case DONE -> {
                // done 事件由 executeStream 在完成 cited 推送和消息落库后统一发送，确保携带 messageId
            }
        }
    }

    private void sendEvent(SseEmitter emitter, String eventName, Object payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            emitter.send(SseEmitter.event().name(eventName).data(json));
        } catch (IOException ex) {
            log.debug("SSE 推送失败（客户端可能已主动断开）: {}", ex.getMessage());
        }
    }

    private void sendErrorAndComplete(SseEmitter emitter, String code, String message) {
        sendEvent(emitter, "error", Map.of("code", code, "message", message == null ? "未知错误" : message));
        emitter.complete();
    }

    private static List<AgentMessage> toAgentHistory(List<ChatMessage> dbMessages) {
        List<AgentMessage> list = new ArrayList<>();
        for (ChatMessage m : dbMessages) {
            if ("USER".equalsIgnoreCase(m.getRole())) {
                list.add(AgentMessage.user(m.getContent()));
            } else if ("ASSISTANT".equalsIgnoreCase(m.getRole())) {
                list.add(AgentMessage.assistant(m.getContent(), List.of()));
            }
        }
        return list;
    }

    private static String formatUserPrompt(ChatStreamRequest req, boolean isNewSession) {
        String selected = safeTrim(req.selectedText());
        String sourceUrl = safeTrim(req.sourceUrl());
        String question = req.question().trim();

        // 追问阶段，或者用户直接自由提问/闲聊（未附带划选原文与来源链接）时，直接发送问题正文
        if (!isNewSession || (selected.isEmpty() && sourceUrl.isEmpty())) {
            return question;
        }
        StringBuilder sb = new StringBuilder();
        if (!selected.isEmpty()) {
            sb.append("【划选原文】\n").append(selected).append("\n");
        }
        if (!sourceUrl.isEmpty()) {
            sb.append("【来源链接】").append(sourceUrl).append("\n");
        }
        sb.append("【我的问题】\n").append(question);
        return sb.toString();
    }

    private static boolean isHotCacheEligible(boolean isNewSession, boolean pureTranslation, ChatStreamRequest req) {
        if (!isNewSession || req.question().trim().length() > 80) {
            return false;
        }
        String selected = safeTrim(req.selectedText());
        if (pureTranslation) {
            // 纯翻译与网页 URL 无关，放宽到 400 字句段均可走高频缓存秒回
            return selected.length() <= 400;
        }
        return selected.length() <= 120 && safeTrim(req.sourceUrl()).isEmpty();
    }

    private static String buildTitle(String question, String selectedText) {
        String q = safeTrim(question);
        String base = !q.isEmpty() ? q : safeTrim(selectedText);
        if (base.isEmpty()) {
            return "新对话";
        }
        String single = base.replaceAll("\\s+", " ");
        return single.length() <= 60 ? single : single.substring(0, 60) + "...";
    }

    private static String safeTrim(String text) {
        return text == null ? "" : text.trim();
    }

    private static String friendlyToolStatus(String toolName) {
        return switch (toolName) {
            case "search_cards" -> "正在检索你的历史知识卡片与盲区...";
            case "read_card" -> "正在精读命中的历史知识卡片...";
            case "web_search" -> "正在联网检索最新资料...";
            case "fetch_url" -> "正在抓取来源页面补全上下文...";
            default -> "正在调用工具: " + toolName;
        };
    }
}
