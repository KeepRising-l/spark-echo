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

        chatService.executeStream(1L, new ChatStreamRequest(null, "三级缓存", "https://docs.spring.io", "怎么解决循环依赖"), new SseEmitter());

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
                sessionMapper,
                messageMapper,
                cardMapper,
                userMapper,
                redisService,
                props,
                objectMapper,
                Executors.newSingleThreadExecutor()
        );
    }
}
