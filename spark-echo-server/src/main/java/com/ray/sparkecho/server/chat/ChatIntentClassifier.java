package com.ray.sparkecho.server.chat;

import java.util.List;

/**
 * 轻量确定性意图识别（零 LLM 消耗），同时供前台 ChatService 与后台 ReviewRuleFilter 复用：
 * 1) 识别「纯翻译请求」：不查知识库、走 1 轮极速直译、不沉淀为知识卡片；
 * 2) 识别「显式查历史盲区请求」：允许 Agent 主动调用 search_cards/read_card 深度串讲。
 */
public final class ChatIntentClassifier {

    private static final List<String> DEEP_TECH_KEYWORDS = List.of(
            "原理", "为什么", "为何", "底层", "源码", "区别", "对比", "怎么实现", "实现",
            "举例", "例子", "实战", "易错", "坑", "面试", "盲区", "卡片", "历史",
            "总结", "分析", "怎么用", "用法", "架构", "设计", "优化", "报错", "异常", "解决",
            "explain", "why", "how ", "difference"
    );

    private static final List<String> DIRECT_TRANSLATE_KEYWORDS = List.of(
            "翻译", "译成", "译为", "直译", "意译", "翻成中文", "翻成汉语", "翻一下", "translate"
    );

    private static final List<String> MEANING_KEYWORDS = List.of(
            "什么意思", "啥意思", "是什么意思", "中文意思", "汉语意思", "啥含义", "什么含义"
    );

    private static final List<String> EXPLICIT_MEMORY_KEYWORDS = List.of(
            "历史", "盲区", "知识卡片", "老卡片", "笔记", "之前问过", "以前问过", "踩过的坑", "串讲"
    );

    private ChatIntentClassifier() {
    }

    /**
     * 判断是否为纯翻译请求（支持英文单词、英文句子/段落/注释翻译，不误杀技术原理问答）。
     */
    public static boolean isPureTranslation(String selectedText, String question) {
        String q = safeTrim(question);
        if (q.isEmpty()) {
            return false;
        }
        String lowerQ = q.toLowerCase();
        for (String deep : DEEP_TECH_KEYWORDS) {
            if (lowerQ.contains(deep)) {
                return false;
            }
        }

        // 1. 明确说出“翻译/translate”等指令
        for (String kw : DIRECT_TRANSLATE_KEYWORDS) {
            if (lowerQ.contains(kw)) {
                // 若带划选原文，提问应较简短；若未划选，允许在提问里直接贴一段英文待翻译
                if (!safeTrim(selectedText).isEmpty()) {
                    return q.length() <= 40;
                }
                return q.length() <= 800;
            }
        }

        // 2. 问“什么意思/啥意思”时，仅当目标是纯英文/拉丁文文本才视作纯翻译，避免误杀“Spring 三级缓存什么意思”
        if (q.length() <= 30) {
            for (String kw : MEANING_KEYWORDS) {
                if (lowerQ.contains(kw)) {
                    String target = !safeTrim(selectedText).isEmpty() ? safeTrim(selectedText) : stripMeaningSuffix(q);
                    return looksLikeForeignText(target);
                }
            }
        }
        return false;
    }

    /**
     * 判断用户是否显式要求检索/串讲个人历史盲区卡片。
     */
    public static boolean isExplicitMemoryQuery(String question) {
        String q = safeTrim(question).toLowerCase();
        if (q.isEmpty()) {
            return false;
        }
        for (String kw : EXPLICIT_MEMORY_KEYWORDS) {
            if (q.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static String stripMeaningSuffix(String question) {
        String cleaned = question;
        for (String kw : MEANING_KEYWORDS) {
            cleaned = cleaned.replace(kw, "");
        }
        return cleaned.replaceAll("[\\s,.!?，。！？:：\"'“”]+", " ").trim();
    }

    private static boolean looksLikeForeignText(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        // 排除明显的代码块（含花括号或分号）
        if (text.contains("{") || text.contains("}") || text.contains(";")) {
            return false;
        }
        int asciiLetters = 0;
        int cjkChars = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                asciiLetters++;
            } else if (c >= 0x4E00 && c <= 0x9FFF) {
                cjkChars++;
            }
        }
        return asciiLetters >= 2 && cjkChars == 0;
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }
}
