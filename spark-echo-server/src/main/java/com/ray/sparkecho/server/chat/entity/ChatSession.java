package com.ray.sparkecho.server.chat.entity;

import java.time.OffsetDateTime;

/**
 * 划词会话草稿主表实体（对应 chat_session）。
 */
public class ChatSession {

    public static final short REVIEW_PENDING = 0;  // 待复盘
    public static final short REVIEW_ARCHIVED = 1; // 已沉淀为知识卡片
    public static final short REVIEW_IGNORED = 2;  // 已忽略（噪音/闲聊）

    private Long id;
    private Long userId;
    private String title;
    private String selectedText;
    private String sourceUrl;
    private Short reviewStatus;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getSelectedText() { return selectedText; }
    public void setSelectedText(String selectedText) { this.selectedText = selectedText; }
    public String getSourceUrl() { return sourceUrl; }
    public void setSourceUrl(String sourceUrl) { this.sourceUrl = sourceUrl; }
    public Short getReviewStatus() { return reviewStatus; }
    public void setReviewStatus(Short reviewStatus) { this.reviewStatus = reviewStatus; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(OffsetDateTime updatedAt) { this.updatedAt = updatedAt; }
}
