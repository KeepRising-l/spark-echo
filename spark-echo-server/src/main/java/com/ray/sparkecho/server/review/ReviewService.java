package com.ray.sparkecho.server.review;

import com.ray.sparkecho.agent.core.AgentContext;
import com.ray.sparkecho.agent.core.AgentLoop;
import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.AgentRunResult;
import com.ray.sparkecho.agent.tool.ToolRegistry;
import com.ray.sparkecho.server.card.entity.DailyReviewReport;
import com.ray.sparkecho.server.card.mapper.DailyReviewReportMapper;
import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.chat.mapper.ChatMessageMapper;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import com.ray.sparkecho.server.common.BizException;
import com.ray.sparkecho.server.config.RabbitMqConfig;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.review.dto.ReviewMessage;
import com.ray.sparkecho.server.review.entity.ReviewTask;
import com.ray.sparkecho.server.review.mapper.ReviewTaskMapper;
import com.ray.sparkecho.server.tool.review.ReviewRunStats;
import com.ray.sparkecho.server.tool.review.ReviewToolFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 后台异步复盘核心编排服务：
 * - 入口双轨：手动触发（MANUAL）与凌晨定时触发（SCHEDULED）均幂等落库 review_task 并投递 RabbitMQ；
 * - 消费执行：Redis 分布式锁防重 -> 第一层规则快筛 -> 第二层 AgentLoop(5读写工具) 查重沉淀 -> 兜底日报 -> 置 SUCCESS。
 */
@Service
public class ReviewService {

    private static final Logger log = LoggerFactory.getLogger(ReviewService.class);
    private static final int MAX_PENDING_SESSIONS_PER_RUN = 25;
    private static final int MAX_CONTENT_CHARS_PER_MSG = 1200;

    private static final String REVIEW_SYSTEM_PROMPT = """
            你是 SparkEcho（星火回声）后台复盘清洗助手。你的职责是将用户今天零散的技术提问会话，清洗沉淀为高价值的个人知识卡片与复盘日报。
            必须严格按以下工作流执行：
            1. 浏览所有待复盘会话，按技术主题聚类；同一主题的多个会话合并处理。
            2. 对明显无长期价值的闲聊、一次性吐槽或纯水对话，调用 ignore_sessions 标记忽略。
            3. 对每个有价值的知识点，建卡前必须先调用 search_similar_cards 查重：
               - 若命中高度相似的老卡片（同一核心概念），调用 merge_knowledge_card 融合新理解并让盲区计数 +1；
               - 若无相似老卡片，调用 create_knowledge_card 沉淀为新知识卡片（必须从工具定义的固定 domain 枚举中选出最匹配的一级知识体系，Markdown 总结要清晰、精炼、直击易错点）。
            4. 确保传入的每一条待复盘 sessionId 都被 create / merge / ignore 其中之一处理，不遗漏。
            5. 所有会话处理完成后，最后调用一次 save_daily_report，生成今日复盘总览 Markdown 与 1~3 道带答案解析的自测题。
            """;

    private final ReviewTaskMapper taskMapper;
    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final DailyReviewReportMapper reportMapper;
    private final ReviewRuleFilter ruleFilter;
    private final ReviewLockService lockService;
    private final ReviewToolFactory reviewToolFactory;
    private final AgentLoop agentLoop;
    private final RabbitTemplate rabbitTemplate;
    private final SparkEchoProperties properties;

    public ReviewService(
            ReviewTaskMapper taskMapper,
            ChatSessionMapper sessionMapper,
            ChatMessageMapper messageMapper,
            DailyReviewReportMapper reportMapper,
            ReviewRuleFilter ruleFilter,
            ReviewLockService lockService,
            ReviewToolFactory reviewToolFactory,
            AgentLoop agentLoop,
            RabbitTemplate rabbitTemplate,
            SparkEchoProperties properties
    ) {
        this.taskMapper = taskMapper;
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.reportMapper = reportMapper;
        this.ruleFilter = ruleFilter;
        this.lockService = lockService;
        this.reviewToolFactory = reviewToolFactory;
        this.agentLoop = agentLoop;
        this.rabbitTemplate = rabbitTemplate;
        this.properties = properties;
    }

    /**
     * 手动点击「立即复盘」：若当天已有进行中的任务直接复用，否则新建任务并异步投递 MQ。
     */
    public ReviewTask triggerManual(Long userId, LocalDate bizDate) {
        LocalDate targetDate = bizDate == null ? LocalDate.now() : bizDate;
        ReviewTask active = taskMapper.findActiveByUserAndDate(userId, targetDate);
        if (active != null) {
            return active;
        }
        // 10 秒防抖窗口：防止前端连点重复提交
        String idempotentKey = "MANUAL:" + userId + ":" + targetDate + ":" + (Instant.now().getEpochSecond() / 10);
        return enqueueTask(userId, targetDate, ReviewTask.TRIGGER_MANUAL, idempotentKey);
    }

    /**
     * 凌晨定时触发：按 (SCHEDULED, userId, bizDate) 严格每日幂等一次。
     */
    public ReviewTask triggerScheduled(Long userId, LocalDate bizDate) {
        LocalDate targetDate = bizDate == null ? LocalDate.now() : bizDate;
        String idempotentKey = "SCHEDULED:" + userId + ":" + targetDate;
        return enqueueTask(userId, targetDate, ReviewTask.TRIGGER_SCHEDULED, idempotentKey);
    }

    private ReviewTask enqueueTask(Long userId, LocalDate bizDate, String triggerType, String idempotentKey) {
        ReviewTask task = new ReviewTask();
        task.setUserId(userId);
        task.setBizDate(bizDate);
        task.setTriggerType(triggerType);
        task.setIdempotentKey(idempotentKey);
        task.setStatus(ReviewTask.STATUS_PENDING);
        task.setRetryCount(0);

        int inserted = taskMapper.insertIgnoreConflict(task);
        if (inserted == 0) {
            return taskMapper.findByIdempotentKey(idempotentKey);
        }

        ReviewMessage message = new ReviewMessage(task.getId(), userId, bizDate, triggerType);
        rabbitTemplate.convertAndSend(RabbitMqConfig.REVIEW_EXCHANGE, RabbitMqConfig.REVIEW_ROUTING_KEY, message);
        return task;
    }

    /**
     * 由 RabbitMQ 消费者调用：执行单次复盘任务的完整两层清洗闭环。
     */
    public void executeReviewTask(ReviewMessage message) {
        Long taskId = message.taskId();
        Long userId = message.userId();
        LocalDate bizDate = message.bizDate() == null ? LocalDate.now() : message.bizDate();

        ReviewTask task = taskMapper.findById(taskId);
        if (task == null) {
            log.warn("复盘任务 #{} 不存在，忽略消费", taskId);
            return;
        }
        if (ReviewTask.STATUS_SUCCESS.equals(task.getStatus())) {
            log.info("复盘任务 #{} 已完成，幂等跳过", taskId);
            return;
        }

        // 1. 获取 Redis 分布式锁，防止同一用户同日复盘并发重跑
        Optional<String> lockTokenOpt = lockService.tryLock(userId, bizDate);
        if (lockTokenOpt.isEmpty()) {
            throw new IllegalStateException("用户 " + userId + " 当日复盘任务正在执行中，稍后重试");
        }
        String lockToken = lockTokenOpt.get();

        try {
            int retries = task.getRetryCount() == null ? 0 : task.getRetryCount();
            taskMapper.updateStatus(taskId, ReviewTask.STATUS_RUNNING, retries, null);

            // 2. 拉取待复盘草稿会话（review_status = 0）
            List<ChatSession> pendingSessions = sessionMapper.listPendingByUser(userId, MAX_PENDING_SESSIONS_PER_RUN);
            if (pendingSessions.isEmpty()) {
                taskMapper.updateStatus(taskId, ReviewTask.STATUS_SUCCESS, retries, null);
                return;
            }

            // 3. 第一层：规则快筛，剔除纯寒暄与极短噪音，不花大模型 Token
            List<Long> fastIgnoredIds = new ArrayList<>();
            Map<ChatSession, List<ChatMessage>> valuableSessions = new LinkedHashMap<>();
            for (ChatSession session : pendingSessions) {
                List<ChatMessage> msgs = messageMapper.listBySessionId(session.getId());
                if (ruleFilter.shouldIgnore(session, msgs)) {
                    fastIgnoredIds.add(session.getId());
                } else {
                    valuableSessions.put(session, msgs);
                }
            }
            if (!fastIgnoredIds.isEmpty()) {
                sessionMapper.batchUpdateReviewStatus(userId, fastIgnoredIds, ChatSession.REVIEW_IGNORED);
            }

            ReviewRunStats stats = new ReviewRunStats(pendingSessions.size(), fastIgnoredIds.size());
            if (valuableSessions.isEmpty()) {
                saveFallbackReport(userId, bizDate, stats, "今日共有 " + pendingSessions.size() + " 条对话，经规则筛选均为简短寒暄或测试消息，未生成新知识卡片。");
                taskMapper.updateStatus(taskId, ReviewTask.STATUS_SUCCESS, retries, null);
                return;
            }

            // 4. 第二层：调唯一 AgentLoop 内核 + 后台 5 个读写工具完成语义查重、建卡/合并、写日报
            String reviewPrompt = buildReviewPrompt(bizDate, valuableSessions);
            ToolRegistry reviewTools = reviewToolFactory.createForTask(userId, bizDate, stats);
            AgentContext context = AgentContext.of(
                    REVIEW_SYSTEM_PROMPT,
                    List.of(AgentMessage.user(reviewPrompt)),
                    reviewTools,
                    properties.getReview().getMaxRounds()
            );

            AgentRunResult runResult = agentLoop.run(context, null);
            log.info("复盘任务 #{} AgentLoop 结束：rounds={}, tokens={}, stoppedByGuard={}, newCards={}, merged={}",
                    taskId, runResult.rounds(), runResult.totalTokens(), runResult.stoppedByGuard(),
                    stats.getNewCardCount(), stats.getBlindSpotHitCount());

            // 5. 兜底保障：若模型未主动调用 save_daily_report，写入简要日报避免空白
            if (!stats.isReportSaved()) {
                String fallbackMd = (runResult.finalAnswer() != null && !runResult.finalAnswer().isBlank())
                        ? runResult.finalAnswer()
                        : ("今日共复盘 " + stats.getTotalSessions() + " 条会话，新沉淀 " + stats.getNewCardCount()
                        + " 张知识卡片，命中老盲区 " + stats.getBlindSpotHitCount() + " 次。");
                saveFallbackReport(userId, bizDate, stats, fallbackMd);
            }

            taskMapper.updateStatus(taskId, ReviewTask.STATUS_SUCCESS, retries, null);
        } finally {
            lockService.unlock(userId, bizDate, lockToken);
        }
    }

    public ReviewTask getTask(Long userId, Long taskId) {
        ReviewTask task = taskMapper.findByIdAndUserId(taskId, userId);
        if (task == null) {
            throw new BizException("REVIEW_TASK_NOT_FOUND", "未找到该复盘任务");
        }
        return task;
    }

    public List<ReviewTask> listRecentTasks(Long userId, int limit) {
        return taskMapper.listRecentByUser(userId, Math.min(Math.max(limit, 1), 30));
    }

    private void saveFallbackReport(Long userId, LocalDate bizDate, ReviewRunStats stats, String summaryMd) {
        DailyReviewReport report = new DailyReviewReport();
        report.setUserId(userId);
        report.setReportDate(bizDate);
        report.setTotalSessions(stats.getTotalSessions());
        report.setNewCardCount(stats.getNewCardCount());
        report.setBlindSpotHitCount(stats.getBlindSpotHitCount());
        report.setSummaryMd(summaryMd);
        report.setQuizJson("[]");
        reportMapper.upsert(report);
    }

    private static String buildReviewPrompt(LocalDate bizDate, Map<ChatSession, List<ChatMessage>> sessions) {
        StringBuilder sb = new StringBuilder();
        sb.append("复盘日期：").append(bizDate).append("\n");
        sb.append("以下是待复盘会话列表（共 ").append(sessions.size()).append(" 条），请逐一研判、查重、建卡/合并/忽略，最后调用 save_daily_report：\n\n");
        for (Map.Entry<ChatSession, List<ChatMessage>> entry : sessions.entrySet()) {
            ChatSession s = entry.getKey();
            sb.append("=== 会话 sessionId=").append(s.getId()).append(" ===\n");
            if (s.getSelectedText() != null && !s.getSelectedText().isBlank()) {
                sb.append("划选原文：").append(truncate(s.getSelectedText(), 400)).append("\n");
            }
            if (s.getSourceUrl() != null && !s.getSourceUrl().isBlank()) {
                sb.append("来源链接：").append(s.getSourceUrl()).append("\n");
            }
            for (ChatMessage m : entry.getValue()) {
                sb.append("[").append(m.getRole()).append("] ")
                        .append(truncate(m.getContent(), MAX_CONTENT_CHARS_PER_MSG)).append("\n");
            }
            sb.append("\n");
        }
        return sb.toString();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "...(已截断)";
    }
}
