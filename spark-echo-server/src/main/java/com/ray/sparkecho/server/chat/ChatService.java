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
import java.util.concurrent.ExecutorService;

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

    private static final String COMPANION_SYSTEM_PROMPT = """
            你是 SparkEcho（星火回声）前台划词伴学助手，面向研发与技术学习者提供精准、简洁、直击本质的解答。
            工具使用守则（严格遵守）：
            1. 回答技术概念或术语前，优先调用 search_cards 检查用户历史上是否沉淀过相关卡片或顽固盲区；
               若命中高相关卡片且摘要不够详细，再调用 read_card 读取全文，并在回答中主动点出“你之前踩过这个坑（已问过 N 次）”帮用户串起记忆。
            2. 基础原理题不要滥用联网搜索；仅当涉及最新版本特性、实时文档、冷门报错排查或你不确定事实时，才调用 web_search。
            3. 当用户划选文本过短缺少上下文，或需要核对来源网页/搜索链接细节时，可调用 fetch_url 抓取正文。
            4. 回答结构清晰、用大白话讲透核心机制，不要堆砌空话。
            """;

    private final AgentLoop agentLoop;
    private final CompanionToolFactory companionToolFactory;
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

            // 2. 新建或校验复用草稿会话（review_status=0 待复盘）
            boolean isNewSession = request.sessionId() == null;
            ChatSession session = resolveOrCreateSession(userId, request);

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

            // 4. 首次简短划词先查 Redis 高频缓存，命中直接秒回省 Token
            boolean cacheEligible = isHotCacheEligible(isNewSession, request);
            if (cacheEligible) {
                Optional<String> cached = chatRedisService.getHotAnswer(request.selectedText(), request.question());
                if (cached.isPresent()) {
                    String answer = cached.get();
                    sendEvent(emitter, "delta", Map.of("content", answer));
                    ChatMessage saved = saveAssistantMessage(session.getId(), answer, List.of(), 0);
                    sendEvent(emitter, "done", Map.of("messageId", saved.getId(), "tokenUsage", 0, "cached", true));
                    emitter.complete();
                    return;
                }
            }

            // 5. 拉取当前会话最近历史消息，组装只读 4 工具集与 AgentContext
            List<ChatMessage> recentDbMsgs = messageMapper.listRecentBySessionId(
                    session.getId(),
                    Math.max(2, properties.getChat().getHistoryLimit())
            );
            List<AgentMessage> history = toAgentHistory(recentDbMsgs);
            // 按单次请求隔离只读工具集与 citedCardIds，避免异步线程串号
            Set<Long> citedCardIds = new LinkedHashSet<>();
            ToolRegistry readOnlyTools = companionToolFactory.createForRequest(userId, citedCardIds);

            AgentContext context = AgentContext.of(
                    COMPANION_SYSTEM_PROMPT,
                    history,
                    readOnlyTools,
                    properties.getChat().getMaxRounds()
            );

            // 6. 启动唯一 AgentLoop 内核，将内核事件实时转换为结构化 SSE 推送给前端
            AgentRunResult runResult = agentLoop.run(context, event -> forwardAgentEvent(emitter, event));

            // 7. 若本轮精读了历史盲区卡片，推送 cited 事件供侧边栏渲染关联标签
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
                sendEvent(emitter, "cited", Map.of("cards", cardViews));
            }

            // 8. 落库 ASSISTANT 消息 + 累加 Redis 每日 Token + 写入高频缓存（仅无个人卡片引用且未熔断时）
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

    private ChatSession resolveOrCreateSession(Long userId, ChatStreamRequest request) {
        if (request.sessionId() != null) {
            ChatSession existing = sessionMapper.findByIdAndUserId(request.sessionId(), userId);
            if (existing == null) {
                throw new BizException("SESSION_NOT_FOUND", "会话不存在或无权访问");
            }
            sessionMapper.touchUpdatedAt(existing.getId());
            return existing;
        }
        ChatSession session = new ChatSession();
        session.setUserId(userId);
        session.setTitle(buildTitle(request.question(), request.selectedText()));
        session.setSelectedText(safeTrim(request.selectedText()));
        session.setSourceUrl(safeTrim(request.sourceUrl()));
        session.setReviewStatus(ChatSession.REVIEW_PENDING);
        sessionMapper.insert(session);
        return session;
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

    private static boolean isHotCacheEligible(boolean isNewSession, ChatStreamRequest req) {
        return isNewSession
                && safeTrim(req.selectedText()).length() <= 120
                && req.question().trim().length() <= 80
                && safeTrim(req.sourceUrl()).isEmpty();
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
