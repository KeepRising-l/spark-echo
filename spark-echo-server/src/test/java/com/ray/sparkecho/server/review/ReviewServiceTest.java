package com.ray.sparkecho.server.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.core.AgentLoop;
import com.ray.sparkecho.agent.llm.LlmClient;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.agent.model.ToolCall;
import com.ray.sparkecho.server.card.entity.DailyReviewReport;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.DailyReviewReportMapper;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.chat.mapper.ChatMessageMapper;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.CardSummaryHit;
import com.ray.sparkecho.server.rag.RagChunkService;
import com.ray.sparkecho.server.rag.RagSearchService;
import com.ray.sparkecho.server.review.dto.ReviewMessage;
import com.ray.sparkecho.server.review.entity.ReviewTask;
import com.ray.sparkecho.server.review.mapper.ReviewTaskMapper;
import com.ray.sparkecho.server.tool.review.ReviewToolFactory;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReviewServiceTest {

    @Test
    void executeReviewTaskRunsRuleFilterAndAllFiveBackgroundTools() {
        ReviewTaskMapper taskMapper = mock(ReviewTaskMapper.class);
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        DailyReviewReportMapper reportMapper = mock(DailyReviewReportMapper.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);
        RagChunkService ragChunkService = mock(RagChunkService.class);
        ReviewLockService lockService = mock(ReviewLockService.class);
        RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);

        LocalDate today = LocalDate.of(2026, 12, 3);
        ReviewTask task = new ReviewTask();
        task.setId(50L);
        task.setUserId(1L);
        task.setBizDate(today);
        task.setStatus(ReviewTask.STATUS_PENDING);
        task.setRetryCount(0);

        when(taskMapper.findById(50L)).thenReturn(task);
        when(lockService.tryLock(1L, today)).thenReturn(Optional.of("lock-uuid"));

        // 准备 3 条待复盘会话：#1 纯寒暄（规则快筛忽略），#2 新知识，#3 老盲区
        ChatSession s1 = session(1L, "");
        ChatSession s2 = session(2L, "pgvector HNSW");
        ChatSession s3 = session(3L, "Spring 三级缓存");
        when(sessionMapper.listPendingByUser(eq(1L), anyInt())).thenReturn(List.of(s1, s2, s3));
        when(messageMapper.listBySessionId(1L)).thenReturn(List.of(msg("USER", "你好")));
        when(messageMapper.listBySessionId(2L)).thenReturn(List.of(msg("USER", "HNSW 索引的原理是什么？")));
        when(messageMapper.listBySessionId(3L)).thenReturn(List.of(msg("USER", "三级缓存怎么解决循环依赖？")));

        when(ragSearchService.hybridSearch(eq(1L), anyString(), anyInt())).thenReturn(List.of(
                new CardSummaryHit(12L, "Spring 三级缓存", "[\"Spring\"]", 2, "ObjectFactory", 0.92, "HYBRID")
        ));

        doAnswer(inv -> {
            KnowledgeCard c = inv.getArgument(0);
            c.setId(88L);
            return 1;
        }).when(cardMapper).insert(any(KnowledgeCard.class));

        KnowledgeCard oldCard = new KnowledgeCard();
        oldCard.setId(12L);
        oldCard.setUserId(1L);
        oldCard.setTitle("Spring 三级缓存");
        oldCard.setDomain("Spring生态");
        oldCard.setMasteryStatus("MASTERED");
        oldCard.setAskCount(2);
        oldCard.setSourceSessionIdsJson("[9]");
        when(cardMapper.findByIdAndUserId(1L, 12L)).thenReturn(oldCard);
        when(ragChunkService.reindexCard(eq(1L), any(), anyString(), anyString(), anyString(), anyString())).thenReturn(1);

        AtomicInteger turn = new AtomicInteger();
        LlmClient stubLlm = (msgs, tools, delta) -> {
            int n = turn.incrementAndGet();
            if (n == 1) {
                return new LlmResponse("", List.of(
                        new ToolCall("t1", "search_similar_cards", "{\"query\":\"Spring 三级缓存\"}")
                ), "tool_calls", 80);
            }
            if (n == 2) {
                return new LlmResponse("", List.of(
                        new ToolCall("t2", "create_knowledge_card",
                                "{\"title\":\"pgvector HNSW 索引\",\"domain\":\"AI Agent与RAG\",\"summary\":\"分层可导航小世界图索引\",\"tags\":[\"PostgreSQL\",\"RAG\"],\"sourceSessionIds\":[2]}"),
                        new ToolCall("t3", "merge_knowledge_card",
                                "{\"cardId\":12,\"title\":\"Spring 三级缓存\",\"mergedSummary\":\"补充了循环依赖代理时机\",\"tags\":[\"Spring\"],\"sourceSessionIds\":[3]}")
                ), "tool_calls", 140);
            }
            if (n == 3) {
                return new LlmResponse("", List.of(
                        new ToolCall("t4", "save_daily_report",
                                "{\"summaryMd\":\"今日新沉淀 HNSW，并复习了老盲区 Spring 三级缓存。\",\"quizList\":[{\"question\":\"为什么需要三级缓存？\",\"answer\":\"支持 AOP 代理延迟生成\",\"explanation\":\"ObjectFactory 避免提前全部创建代理\"}]}")
                ), "tool_calls", 120);
            }
            return new LlmResponse("复盘完成。", List.of(), "stop", 30);
        };

        ObjectMapper mapper = new ObjectMapper();
        ReviewToolFactory toolFactory = new ReviewToolFactory(
                ragSearchService, ragChunkService, cardMapper, sessionMapper, reportMapper, mapper
        );
        ReviewService reviewService = new ReviewService(
                taskMapper, sessionMapper, messageMapper, reportMapper,
                new ReviewRuleFilter(), lockService, toolFactory,
                new AgentLoop(stubLlm, mapper), rabbitTemplate, new SparkEchoProperties()
        );

        reviewService.executeReviewTask(new ReviewMessage(50L, 1L, today, ReviewTask.TRIGGER_MANUAL));

        // 1. 规则快筛忽略会话 #1
        verify(sessionMapper).batchUpdateReviewStatus(1L, List.of(1L), ChatSession.REVIEW_IGNORED);
        // 2. 新建卡片 #88（带知识域与初始 LEARNING 状态）并重建向量，归档会话 #2
        ArgumentCaptor<KnowledgeCard> insertedCaptor = ArgumentCaptor.forClass(KnowledgeCard.class);
        verify(cardMapper).insert(insertedCaptor.capture());
        assertEquals("AI Agent与RAG", insertedCaptor.getValue().getDomain());
        assertEquals("LEARNING", insertedCaptor.getValue().getMasteryStatus());
        verify(ragChunkService).reindexCard(eq(1L), eq(88L), eq("AI Agent与RAG"), eq("pgvector HNSW 索引"), anyString(), anyString());
        verify(sessionMapper).batchUpdateReviewStatus(1L, List.of(2L), ChatSession.REVIEW_ARCHIVED);
        // 3. 合并老盲区卡片 #12（状态重置回 LEARNING）并重建向量，归档会话 #3
        ArgumentCaptor<KnowledgeCard> mergedCaptor = ArgumentCaptor.forClass(KnowledgeCard.class);
        verify(cardMapper).updateMergedCard(mergedCaptor.capture());
        assertEquals("LEARNING", mergedCaptor.getValue().getMasteryStatus());
        verify(ragChunkService).reindexCard(eq(1L), eq(12L), eq("Spring生态"), eq("Spring 三级缓存"), anyString(), anyString());
        verify(sessionMapper).batchUpdateReviewStatus(1L, List.of(3L), ChatSession.REVIEW_ARCHIVED);
        // 4. 保存日报，校验统计数与自测题
        ArgumentCaptor<DailyReviewReport> reportCaptor = ArgumentCaptor.forClass(DailyReviewReport.class);
        verify(reportMapper).upsert(reportCaptor.capture());
        DailyReviewReport savedReport = reportCaptor.getValue();
        assertEquals(3, savedReport.getTotalSessions());
        assertEquals(1, savedReport.getNewCardCount());
        assertEquals(1, savedReport.getBlindSpotHitCount());
        assertTrue(savedReport.getQuizJson().contains("为什么需要三级缓存"));
        // 5. 任务置 SUCCESS 且必定释放分布式锁
        verify(taskMapper).updateStatus(50L, ReviewTask.STATUS_RUNNING, 0, null);
        verify(taskMapper).updateStatus(50L, ReviewTask.STATUS_SUCCESS, 0, null);
        verify(lockService).unlock(1L, today, "lock-uuid");
    }

    private static ChatSession session(Long id, String selectedText) {
        ChatSession s = new ChatSession();
        s.setId(id);
        s.setUserId(1L);
        s.setSelectedText(selectedText);
        s.setReviewStatus(ChatSession.REVIEW_PENDING);
        return s;
    }

    private static ChatMessage msg(String role, String content) {
        ChatMessage m = new ChatMessage();
        m.setRole(role);
        m.setContent(content);
        return m;
    }
}
