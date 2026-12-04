package com.ray.sparkecho.server.review;

import com.ray.sparkecho.server.chat.ChatIntentClassifier;
import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * 第一层确定性规则快筛：不消耗 LLM Token，直接剔除极短寒暄、纯测试或纯翻译类会话（含长英文句段翻译）。
 */
@Component
public class ReviewRuleFilter {

    private static final Set<String> CHITCHAT_WORDS = Set.of(
            "你好", "您好", "hi", "hello", "hey", "在吗", "谢谢", "感谢", "好的", "收到",
            "ok", "okay", "测试", "test", "ping", "1", "111", "哈哈", "嗯", "拜拜"
    );

    public boolean shouldIgnore(ChatSession session, List<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return true;
        }
        String selected = session.getSelectedText() == null ? "" : session.getSelectedText().trim();
        List<ChatMessage> userMsgs = messages.stream()
                .filter(m -> "USER".equalsIgnoreCase(m.getRole()))
                .toList();
        if (userMsgs.isEmpty()) {
            return true;
        }

        // 多轮深度追问直接放行给复盘 Agent 研判
        if (userMsgs.size() >= 2) {
            return false;
        }

        String rawContent = userMsgs.get(0).getContent() == null ? "" : userMsgs.get(0).getContent().trim();
        String question = extractUserQuestion(rawContent);
        String normalizedQ = question.replaceAll("[\\s,.!?，。！？~～]+", "").toLowerCase();

        // 1. 纯寒暄/测试语且没有划选技术正文
        if (selected.isEmpty() && (CHITCHAT_WORDS.contains(normalizedQ) || normalizedQ.length() <= 4)) {
            return true;
        }

        // 2. 纯翻译类请求兜底（单词或整段英文句子翻译均不进入知识卡片库）
        return ChatIntentClassifier.isPureTranslation(selected, question);
    }

    // 兼容 ChatService.formatUserPrompt 落库格式：【划选原文】...\n【我的问题】\nxxx
    private static String extractUserQuestion(String raw) {
        int idx = raw.lastIndexOf("【我的问题】");
        if (idx >= 0) {
            return raw.substring(idx + "【我的问题】".length()).trim();
        }
        return raw;
    }
}
