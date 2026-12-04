package com.ray.sparkecho.server.review;

import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewRuleFilterTest {

    private final ReviewRuleFilter filter = new ReviewRuleFilter();

    @Test
    void ignoresShortChitchatAndSingleWordTranslation() {
        ChatSession chitchat = new ChatSession();
        chitchat.setSelectedText("");
        assertTrue(filter.shouldIgnore(chitchat, List.of(msg("USER", "你好！"))));

        ChatSession wordTranslate = new ChatSession();
        wordTranslate.setSelectedText("idempotent");
        assertTrue(filter.shouldIgnore(wordTranslate, List.of(msg("USER", "什么意思"))));

        ChatSession sentenceTranslate = new ChatSession();
        sentenceTranslate.setSelectedText("Eventually consistent reads may return stale data when replicas lag.");
        assertTrue(filter.shouldIgnore(sentenceTranslate, List.of(msg(
                "USER",
                "【划选原文】\nEventually consistent reads may return stale data when replicas lag.\n【我的问题】\n翻译成中文"
        ))));
    }

    @Test
    void keepsTechnicalQuestionsAndMultiTurnConversations() {
        ChatSession tech = new ChatSession();
        tech.setSelectedText("CREATE INDEX ON knowledge_chunk USING hnsw");
        assertFalse(filter.shouldIgnore(tech, List.of(msg("USER", "HNSW 索引的原理是什么？"))));

        ChatSession multiTurn = new ChatSession();
        multiTurn.setSelectedText("");
        assertFalse(filter.shouldIgnore(multiTurn, List.of(
                msg("USER", "你好"),
                msg("ASSISTANT", "你好"),
                msg("USER", "帮我讲讲 RabbitMQ 死信队列")
        )));
    }

    private static ChatMessage msg(String role, String content) {
        ChatMessage m = new ChatMessage();
        m.setRole(role);
        m.setContent(content);
        return m;
    }
}
