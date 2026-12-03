package com.ray.sparkecho.server.chat.entity;

import java.time.OffsetDateTime;

/**
 * 对话消息草稿明细实体（对应 chat_message）。
 */
public class ChatMessage {

    private Long id;
    private Long sessionId;
    private String role;             // USER / ASSISTANT / TOOL
    private String content;
    private String toolName;
    private String citedCardIdsJson; // JSONB 数组字符串，如 [12, 18]
    private Integer tokenUsage;
    private OffsetDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getSessionId() { return sessionId; }
    public void setSessionId(Long sessionId) { this.sessionId = sessionId; }
    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public String getToolName() { return toolName; }
    public void setToolName(String toolName) { this.toolName = toolName; }
    public String getCitedCardIdsJson() { return citedCardIdsJson; }
    public void setCitedCardIdsJson(String citedCardIdsJson) { this.citedCardIdsJson = citedCardIdsJson; }
    public Integer getTokenUsage() { return tokenUsage; }
    public void setTokenUsage(Integer tokenUsage) { this.tokenUsage = tokenUsage; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
}
