package com.ray.sparkecho.server.card.dto;

/**
 * 单个知识体系下的卡片聚合统计（供 MyBatis 映射及前端知识目录树展示）。
 */
public class DomainStat {

    private String domain;
    private int total;
    private int learningCount;
    private int masteredCount;
    private int dueReviewCount;

    public DomainStat() {
    }

    public DomainStat(String domain, int total, int learningCount, int masteredCount) {
        this(domain, total, learningCount, masteredCount, learningCount);
    }

    public DomainStat(String domain, int total, int learningCount, int masteredCount, int dueReviewCount) {
        this.domain = domain;
        this.total = total;
        this.learningCount = learningCount;
        this.masteredCount = masteredCount;
        this.dueReviewCount = dueReviewCount;
    }

    public String getDomain() { return domain; }
    public void setDomain(String domain) { this.domain = domain; }
    public int getTotal() { return total; }
    public void setTotal(int total) { this.total = total; }
    public int getLearningCount() { return learningCount; }
    public void setLearningCount(int learningCount) { this.learningCount = learningCount; }
    public int getMasteredCount() { return masteredCount; }
    public void setMasteredCount(int masteredCount) { this.masteredCount = masteredCount; }
    public int getDueReviewCount() { return dueReviewCount; }
    public void setDueReviewCount(int dueReviewCount) { this.dueReviewCount = dueReviewCount; }
}
