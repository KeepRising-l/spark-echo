package com.ray.sparkecho.server.review;

import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 第一层确定性规则快筛：不消耗 LLM Token，直接剔除极短寒暄、纯测试或单英文词翻译类会话。
 */
@Component
public class ReviewRuleFilter {

    private static final Set<String> CHITCHAT_WORDS = Set.of(
            "你好", "您好", "hi", "hello", "hey", "在吗", "谢谢", "感谢", "好的", "收到",
            "ok", "okay", "测试", "test", "ping", "1", "111", "哈哈", "嗯", "拜拜"
    );

    private static final Pattern SINGLE_ENGLISH_WORD = Pattern.compile("^[a-zA-Z-]{1,24}$");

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

        String question = userMsgs.get(0).getContent() == null ? "" : userMsgs.get(0).getContent().trim();
        String normalizedQ = question.replaceAll("[\\s,.!?，。！？~～]+", "").toLowerCase();

        // 1. 纯寒暄/测试语且没有划选技术正文
        if (selected.isEmpty() && (CHITCHAT_WORDS.contains(normalizedQ) || normalizedQ.length() <= 4)) {
            return true;
        }

        // 2. 纯单个英文单词翻译（例如只划了一个词且问题只是“什么意思/翻译”）
        if (!selected.isEmpty() && SINGLE_ENGLISH_WORD.matcher(selected).matches()) {
            if (question.contains("翻译") || question.contains("啥意思") || question.contains("什么意思")) {
                return question.length() <= 35;
            }
        }
        return false;
    }
}
