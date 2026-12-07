package com.ray.sparkecho.server.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.core.AgentLoop;
import com.ray.sparkecho.agent.llm.LlmClient;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.agent.model.ToolCall;
import com.ray.sparkecho.server.card.entity.KnowledgeCard;
import com.ray.sparkecho.server.card.mapper.KnowledgeCardMapper;
import com.ray.sparkecho.server.chat.dto.ChatStreamRequest;
import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.chat.mapper.ChatMessageMapper;
import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import com.ray.sparkecho.server.common.mapper.SysUserMapper;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.ray.sparkecho.server.rag.CardSummaryHit;
import com.ray.sparkecho.server.rag.RagSearchService;
import com.ray.sparkecho.server.tool.companion.CompanionToolFactory;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatServiceTest {

    @Test
    void executeStreamRejectsWhenDailyTokenLimitExceeded() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        ChatRedisService redisService = mock(ChatRedisService.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);

        when(userMapper.findDailyTokenLimit(1L)).thenReturn(1000);
        when(redisService.isDailyTokenLimitExceeded(1L, 1000)).thenReturn(true);

        ChatService chatService = buildService(
                (msgs, tools, delta) -> { throw new AssertionError("超额限流时不应调用大模型"); },
                ragSearchService, sessionMapper, messageMapper, cardMapper, userMapper, redisService
        );

        chatService.executeStream(1L, new ChatStreamRequest(null, "HNSW", null, "什么意思"), new SseEmitter());

        verify(sessionMapper, never()).insert(any());
        verify(messageMapper, never()).insert(any());
    }

    @Test
    void executeStreamRunsRagToolLoopAndPersistsCitedCardIds() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        ChatRedisService redisService = mock(ChatRedisService.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);

        when(userMapper.findDailyTokenLimit(1L)).thenReturn(100_000);
        when(redisService.isDailyTokenLimitExceeded(1L, 100_000)).thenReturn(false);
        when(redisService.getHotAnswer(any(), any())).thenReturn(Optional.empty());

        doAnswer(inv -> {
            ChatSession s = inv.getArgument(0);
            s.setId(101L);
            return 1;
        }).when(sessionMapper).insert(any(ChatSession.class));

        AtomicInteger msgIdSeq = new AtomicInteger(500);
        doAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            m.setId((long) msgIdSeq.incrementAndGet());
            return 1;
        }).when(messageMapper).insert(any(ChatMessage.class));

        ChatMessage userDbMsg = new ChatMessage();
        userDbMsg.setRole("USER");
        userDbMsg.setContent("【划选原文】三级缓存\n【我的问题】怎么解决循环依赖");
        when(messageMapper.listRecentBySessionId(eq(101L), anyInt())).thenReturn(List.of(userDbMsg));

        when(ragSearchService.hybridSearch(eq(1L), eq("循环依赖"), anyInt())).thenReturn(List.of(
                new CardSummaryHit(12L, "Spring 三级缓存", "[\"Spring\"]", 3, "ObjectFactory", 0.95, "HYBRID")
        ));

        KnowledgeCard card12 = new KnowledgeCard();
        card12.setId(12L);
        card12.setTitle("Spring 三级缓存");
        card12.setAskCount(3);
        card12.setSummary("完整原理：二级缓存存早期对象，三级缓存存 ObjectFactory。");
        when(cardMapper.findByIdAndUserId(1L, 12L)).thenReturn(card12);
        when(cardMapper.findByIds(1L, List.of(12L))).thenReturn(List.of(card12));

        AtomicInteger turn = new AtomicInteger();
        LlmClient stubLlm = (msgs, tools, onDelta) -> {
            int n = turn.incrementAndGet();
            if (n == 1) {
                return new LlmResponse("", List.of(new ToolCall("c1", "search_cards", "{\"query\":\"循环依赖\"}")), "tool_calls", 100);
            }
            if (n == 2) {
                return new LlmResponse("", List.of(new ToolCall("c2", "read_card", "{\"cardId\":12}")), "tool_calls", 80);
            }
            onDelta.accept("你之前已经问过 3 次 Spring 三级缓存了，核心是用 ObjectFactory 延迟生成代理。");
            return new LlmResponse("你之前已经问过 3 次 Spring 三级缓存了，核心是用 ObjectFactory 延迟生成代理。", List.of(), "stop", 120);
        };

        ChatService chatService = buildService(
                stubLlm, ragSearchService, sessionMapper, messageMapper, cardMapper, userMapper, redisService
        );

        chatService.executeStream(1L, new ChatStreamRequest(null, "三级缓存", "https://docs.spring.io", "查一下我历史盲区，怎么解决循环依赖"), new SseEmitter());

        // 校验 USER + ASSISTANT 共落库 2 条消息，且 ASSISTANT 携带 cited_card_ids=[12] 与 tokenUsage=300
        ArgumentCaptor<ChatMessage> msgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, times(2)).insert(msgCaptor.capture());
        ChatMessage savedAssistant = msgCaptor.getAllValues().get(1);
        assertEquals("ASSISTANT", savedAssistant.getRole());
        assertEquals("[12]", savedAssistant.getCitedCardIdsJson());
        assertEquals(300, savedAssistant.getTokenUsage());
        assertTrue(savedAssistant.getContent().contains("3 次"));

        verify(redisService).addTokenUsage(1L, 300);
        verify(cardMapper).findByIds(1L, List.of(12L));
    }

    @Test
    void executeStreamReturnsHotCachedAnswerWithoutCallingLlm() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        ChatRedisService redisService = mock(ChatRedisService.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);

        when(userMapper.findDailyTokenLimit(1L)).thenReturn(100_000);
        when(redisService.isDailyTokenLimitExceeded(1L, 100_000)).thenReturn(false);
        when(redisService.getHotAnswer("idempotent", "什么意思")).thenReturn(Optional.of("幂等：重复执行多次结果一致。"));

        doAnswer(inv -> {
            ChatSession s = inv.getArgument(0);
            s.setId(202L);
            return 1;
        }).when(sessionMapper).insert(any(ChatSession.class));
        doAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            m.setId(601L);
            return 1;
        }).when(messageMapper).insert(any(ChatMessage.class));

        ChatService chatService = buildService(
                (msgs, tools, delta) -> { throw new AssertionError("命中高频缓存时不应调用大模型"); },
                ragSearchService, sessionMapper, messageMapper, cardMapper, userMapper, redisService
        );

        chatService.executeStream(1L, new ChatStreamRequest(null, "idempotent", null, "什么意思"), new SseEmitter());

        ArgumentCaptor<ChatMessage> msgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, times(2)).insert(msgCaptor.capture());
        assertEquals("幂等：重复执行多次结果一致。", msgCaptor.getAllValues().get(1).getContent());
        assertEquals(0, msgCaptor.getAllValues().get(1).getTokenUsage());
    }

    @Test
    void executeStreamSupportsFreeFormChatWithoutSelectedText() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        ChatRedisService redisService = mock(ChatRedisService.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);

        when(userMapper.findDailyTokenLimit(1L)).thenReturn(100_000);
        when(redisService.isDailyTokenLimitExceeded(1L, 100_000)).thenReturn(false);
        when(redisService.getHotAnswer(null, "你好，随便聊聊")).thenReturn(Optional.empty());

        doAnswer(inv -> {
            ChatSession s = inv.getArgument(0);
            assertEquals("", s.getSelectedText());
            s.setId(303L);
            return 1;
        }).when(sessionMapper).insert(any(ChatSession.class));
        doAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            m.setId(701L);
            return 1;
        }).when(messageMapper).insert(any(ChatMessage.class));

        ChatMessage userDbMsg = new ChatMessage();
        userDbMsg.setRole("USER");
        userDbMsg.setContent("你好，随便聊聊");
        when(messageMapper.listRecentBySessionId(eq(303L), anyInt())).thenReturn(List.of(userDbMsg));

        ChatService chatService = buildService(
                (msgs, tools, delta) -> new LlmResponse("你好！有什么想聊或想查的随时问我。", List.of(), "stop", 50),
                ragSearchService, sessionMapper, messageMapper, cardMapper, userMapper, redisService
        );

        chatService.executeStream(1L, new ChatStreamRequest(null, null, null, "你好，随便聊聊"), new SseEmitter());

        ArgumentCaptor<ChatMessage> msgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, times(2)).insert(msgCaptor.capture());
        assertEquals("你好，随便聊聊", msgCaptor.getAllValues().get(0).getContent());
        assertEquals("你好！有什么想聊或想查的随时问我。", msgCaptor.getAllValues().get(1).getContent());
    }

    @Test
    void executeStreamSkipsRagAndMarksIgnoredForPureTranslationThenRestoresOnFollowUp() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        ChatRedisService redisService = mock(ChatRedisService.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);

        when(userMapper.findDailyTokenLimit(1L)).thenReturn(100_000);
        when(redisService.isDailyTokenLimitExceeded(1L, 100_000)).thenReturn(false);
        when(redisService.getHotAnswer(any(), any())).thenReturn(Optional.empty());

        ChatSession created = new ChatSession();
        doAnswer(inv -> {
            ChatSession s = inv.getArgument(0);
            s.setId(404L);
            created.setId(404L);
            created.setUserId(s.getUserId());
            created.setReviewStatus(s.getReviewStatus());
            return 1;
        }).when(sessionMapper).insert(any(ChatSession.class));
        when(sessionMapper.findByIdAndUserId(404L, 1L)).thenReturn(created);

        AtomicInteger msgId = new AtomicInteger(800);
        doAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            m.setId((long) msgId.incrementAndGet());
            return 1;
        }).when(messageMapper).insert(any(ChatMessage.class));

        ChatMessage userDbMsg = new ChatMessage();
        userDbMsg.setRole("USER");
        userDbMsg.setContent("翻译成中文");
        when(messageMapper.listRecentBySessionId(eq(404L), anyInt())).thenReturn(List.of(userDbMsg));

        LlmClient stubLlm = (msgs, tools, onDelta) -> {
            // 纯翻译首轮不挂载任何工具，保证 1 轮极速直出
            if (msgs.get(0).content().contains("翻译助手")) {
                assertTrue(tools.isEmpty(), "纯翻译模式不应挂载任何工具");
            }
            onDelta.accept("最终一致性读可能返回旧数据。");
            return new LlmResponse("最终一致性读可能返回旧数据。", List.of(), "stop", 40);
        };

        ChatService chatService = buildService(
                stubLlm, ragSearchService, sessionMapper, messageMapper, cardMapper, userMapper, redisService
        );

        // 1. 纯翻译：review_status 直接置为 2（已忽略），且绝不调用 RAG 检索
        chatService.executeStream(
                1L,
                new ChatStreamRequest(null, "Eventually consistent reads may return stale data.", "https://docs.example.com", "翻译成中文"),
                new SseEmitter()
        );
        assertEquals(ChatSession.REVIEW_IGNORED, created.getReviewStatus());
        verify(ragSearchService, never()).hybridSearch(any(), any(), anyInt());

        // 2. 同会话后续追问技术原理：自动把 review_status 从 2 恢复为 0（待复盘）
        chatService.executeStream(
                1L,
                new ChatStreamRequest(404L, null, null, "这里主从复制延迟导致读到旧数据的底层原理是什么？"),
                new SseEmitter()
        );
        verify(sessionMapper).batchUpdateReviewStatus(1L, List.of(404L), ChatSession.REVIEW_PENDING);
    }

    @Test
    void executeStreamAttachesHighScoreParallelRecallWithoutBlockingFirstRound() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        ChatRedisService redisService = mock(ChatRedisService.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);

        when(userMapper.findDailyTokenLimit(1L)).thenReturn(100_000);
        when(redisService.isDailyTokenLimitExceeded(1L, 100_000)).thenReturn(false);
        when(redisService.getHotAnswer(any(), any())).thenReturn(Optional.empty());

        doAnswer(inv -> {
            ChatSession s = inv.getArgument(0);
            s.setId(505L);
            return 1;
        }).when(sessionMapper).insert(any(ChatSession.class));
        doAnswer(inv -> {
            ChatMessage m = inv.getArgument(0);
            m.setId(901L);
            return 1;
        }).when(messageMapper).insert(any(ChatMessage.class));

        ChatMessage userDbMsg = new ChatMessage();
        userDbMsg.setRole("USER");
        userDbMsg.setContent("讲透 HNSW 原理");
        when(messageMapper.listRecentBySessionId(eq(505L), anyInt())).thenReturn(List.of(userDbMsg));

        // 并行召回返回 1 条高分卡(0.88) + 1 条低分噪音卡(0.55)，仅高分卡应进入 cited
        when(ragSearchService.hybridSearch(eq(1L), any(), eq(3))).thenReturn(List.of(
                new CardSummaryHit(33L, "HNSW 索引原理", "[\"pgvector\"]", 2, "分层小世界图", 0.88, "HYBRID"),
                new CardSummaryHit(44L, "无关卡片", "[]", 1, "噪音", 0.55, "KEYWORD")
        ));
        KnowledgeCard card33 = new KnowledgeCard();
        card33.setId(33L);
        card33.setTitle("HNSW 索引原理");
        card33.setAskCount(2);
        when(cardMapper.findByIds(1L, List.of(33L))).thenReturn(List.of(card33));

        ChatService chatService = buildService(
                (msgs, tools, onDelta) -> new LlmResponse("HNSW 是分层可导航小世界图。", List.of(), "stop", 60),
                ragSearchService, sessionMapper, messageMapper, cardMapper, userMapper, redisService
        );

        chatService.executeStream(1L, new ChatStreamRequest(null, "HNSW", null, "讲透原理"), new SseEmitter());

        ArgumentCaptor<ChatMessage> msgCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messageMapper, times(2)).insert(msgCaptor.capture());
        assertEquals("[33]", msgCaptor.getAllValues().get(1).getCitedCardIdsJson());
        verify(cardMapper).findByIds(1L, List.of(33L));
    }

    @Test
    void deleteSessionAndCleanupProcessedDelegateToMapper() {
        ChatSessionMapper sessionMapper = mock(ChatSessionMapper.class);
        ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
        KnowledgeCardMapper cardMapper = mock(KnowledgeCardMapper.class);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        ChatRedisService redisService = mock(ChatRedisService.class);
        RagSearchService ragSearchService = mock(RagSearchService.class);

        when(sessionMapper.deleteByIdAndUserId(15L, 1L)).thenReturn(1);
        when(sessionMapper.deleteByIdAndUserId(99L, 1L)).thenReturn(0);
        when(sessionMapper.deleteProcessedByUserId(1L)).thenReturn(6);

        ChatService chatService = buildService(
                (msgs, tools, onDelta) -> new LlmResponse("", List.of(), "stop", 0),
                ragSearchService, sessionMapper, messageMapper, cardMapper, userMapper, redisService
        );

        chatService.deleteSession(1L, 15L);
        verify(sessionMapper).deleteByIdAndUserId(15L, 1L);

        org.junit.jupiter.api.Assertions.assertThrows(
                com.ray.sparkecho.server.common.BizException.class,
                () -> chatService.deleteSession(1L, 99L)
        );
        assertEquals(6, chatService.deleteProcessedSessions(1L));
    }

    private static ChatService buildService(
            LlmClient llmClient,
            RagSearchService ragSearchService,
            ChatSessionMapper sessionMapper,
            ChatMessageMapper messageMapper,
            KnowledgeCardMapper cardMapper,
            SysUserMapper userMapper,
            ChatRedisService redisService
    ) {
        ObjectMapper objectMapper = new ObjectMapper();
        SparkEchoProperties props = new SparkEchoProperties();
        CompanionToolFactory toolFactory = new CompanionToolFactory(ragSearchService, cardMapper, props, objectMapper, null);
        return new ChatService(
                new AgentLoop(llmClient, objectMapper),
                toolFactory,
                ragSearchService,
                sessionMapper,
                messageMapper,
                cardMapper,
                userMapper,
                redisService,
                props,
                objectMapper,
                Executors.newFixedThreadPool(2)
        );
    }
}
