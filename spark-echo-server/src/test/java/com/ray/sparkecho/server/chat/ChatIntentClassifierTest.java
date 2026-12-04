package com.ray.sparkecho.server.chat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatIntentClassifierTest {

    @Test
    void detectsPureTranslationForWordsAndLongEnglishSentences() {
        assertTrue(ChatIntentClassifier.isPureTranslation("idempotent", "什么意思"));
        assertTrue(ChatIntentClassifier.isPureTranslation(
                "Eventually consistent reads may return stale data when replicas lag behind the primary.",
                "翻译成中文"
        ));
        assertTrue(ChatIntentClassifier.isPureTranslation(
                "// Single invocation creates an isolated context and cleans up on failure.",
                "翻译一下"
        ));
        assertTrue(ChatIntentClassifier.isPureTranslation(
                "",
                "翻译成中文：Lock-free algorithms rely on atomic compare-and-swap primitives."
        ));
    }

    @Test
    void doesNotMisclassifyTechnicalConceptOrDeepFollowUpAsPureTranslation() {
        assertFalse(ChatIntentClassifier.isPureTranslation("Spring 三级缓存", "什么意思"));
        assertFalse(ChatIntentClassifier.isPureTranslation(
                "Eventually consistent reads may return stale data.",
                "翻译一下并讲讲底层原理和易错点"
        ));
        assertFalse(ChatIntentClassifier.isPureTranslation(
                "public final class AgentArmoryService { }",
                "什么意思"
        ));
        assertFalse(ChatIntentClassifier.isPureTranslation(
                "HNSW index",
                "结合实际后端场景举个例子说明"
        ));
    }

    @Test
    void detectsExplicitMemoryQueries() {
        assertTrue(ChatIntentClassifier.isExplicitMemoryQuery("查一下我历史知识卡片里有没有相关老盲区，帮我串起来讲"));
        assertTrue(ChatIntentClassifier.isExplicitMemoryQuery("我之前问过这个问题吗？"));
        assertFalse(ChatIntentClassifier.isExplicitMemoryQuery("用大白话讲透这段代码的原理"));
    }
}
