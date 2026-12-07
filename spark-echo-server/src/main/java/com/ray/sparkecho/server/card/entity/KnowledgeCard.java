package com.ray.sparkecho.server.card.entity;

import java.time.OffsetDateTime;

/**
 * 知识卡片/顽固盲区实体（对应 knowledge_card 表）。
 */
public class KnowledgeCard {

    private Long id;
    private Long userId;
    private String title;
    private String summary;
    private String tagsJson;            // JSONB 数组字符串，如 ["Spring","缓存"]
    private String domain;              // 受控一级知识体系
    private String masteryStatus;       // LEARNING / MASTERED
    private Integer askCount;           // 反复问到的盲区频次
    private String sourceSessionIdsJson;// 溯源会话 ID 数组 JSON
    private OffsetDateTime lastAskedAt;
    private OffsetDateTime lastReviewedAt;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }
    public String getTagsJson() { return tagsJson; }
    public void setTagsJson(String tagsJson) { this.tagsJson = tagsJson; }
    public String getDomain() { return domain; }
    public void setDomain(String domain) { this.domain = domain; }
    public String getMasteryStatus() { return masteryStatus; }
    public void setMasteryStatus(String masteryStatus) { this.masteryStatus = masteryStatus; }
    public Integer getAskCount() { return askCount; }
    public void setAskCount(Integer askCount) { this.askCount = askCount; }
    public String getSourceSessionIdsJson() { return sourceSessionIdsJson; }
    public void setSourceSessionIdsJson(String sourceSessionIdsJson) { this.sourceSessionIdsJson = sourceSessionIdsJson; }
    public OffsetDateTime getLastAskedAt() { return lastAskedAt; }
    public void setLastAskedAt(OffsetDateTime lastAskedAt) { this.lastAskedAt = lastAskedAt; }
    public OffsetDateTime getLastReviewedAt() { return lastReviewedAt; }
    public void setLastReviewedAt(OffsetDateTime lastReviewedAt) { this.lastReviewedAt = lastReviewedAt; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(OffsetDateTime updatedAt) { this.updatedAt = updatedAt; }
}
