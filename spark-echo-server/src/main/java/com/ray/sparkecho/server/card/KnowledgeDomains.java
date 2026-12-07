package com.ray.sparkecho.server.card;

import java.util.List;
import java.util.Locale;

/**
 * 受控一级知识体系白名单与极简两态掌握状态常量。
 */
public final class KnowledgeDomains {

    public static final String DEFAULT_DOMAIN = "其他";
    public static final String STATUS_LEARNING = "LEARNING";
    public static final String STATUS_MASTERED = "MASTERED";

    public static final List<String> ALL_DOMAINS = List.of(
            "Java基础与集合",
            "Java并发与JUC",
            "JVM",
            "Spring生态",
            "MySQL与数据库",
            "Redis与缓存",
            "消息队列",
            "计算机网络",
            "操作系统与Linux",
            "AI Agent与RAG",
            "系统设计与架构",
            "前端与工程化",
            DEFAULT_DOMAIN
    );

    private KnowledgeDomains() {
    }

    /**
     * 将模型输出或外部传入的知识域规整到 13 个受控枚举中，未命中时兜底返回「其他」。
     */
    public static String normalizeDomain(String raw) {
        String matched = matchCanonicalDomain(raw);
        return matched != null ? matched : DEFAULT_DOMAIN;
    }

    /**
     * 严格匹配白名单知识域（忽略首尾空格与英文字母大小写），未命中返回 null。
     */
    public static String matchCanonicalDomain(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        for (String candidate : ALL_DOMAINS) {
            if (candidate.equalsIgnoreCase(trimmed)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 严格校验掌握状态（仅允许 LEARNING / MASTERED），非法返回 null。
     */
    public static String matchMasteryStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (STATUS_LEARNING.equals(upper) || STATUS_MASTERED.equals(upper)) {
            return upper;
        }
        return null;
    }

    public static int domainOrder(String domain) {
        int idx = ALL_DOMAINS.indexOf(domain);
        return idx >= 0 ? idx : ALL_DOMAINS.size();
    }
}
