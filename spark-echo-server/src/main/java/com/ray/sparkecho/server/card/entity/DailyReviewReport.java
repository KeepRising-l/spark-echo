package com.ray.sparkecho.server.card.entity;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * 每日复盘日报实体（对应 daily_review_report 表，1人1天1份）。
 */
public class DailyReviewReport {

    private Long id;
    private Long userId;
    private LocalDate reportDate;
    private Integer totalSessions;
    private Integer newCardCount;
    private Integer blindSpotHitCount;
    private String summaryMd;
    private String quizJson;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public LocalDate getReportDate() { return reportDate; }
    public void setReportDate(LocalDate reportDate) { this.reportDate = reportDate; }
    public Integer getTotalSessions() { return totalSessions; }
    public void setTotalSessions(Integer totalSessions) { this.totalSessions = totalSessions; }
    public Integer getNewCardCount() { return newCardCount; }
    public void setNewCardCount(Integer newCardCount) { this.newCardCount = newCardCount; }
    public Integer getBlindSpotHitCount() { return blindSpotHitCount; }
    public void setBlindSpotHitCount(Integer blindSpotHitCount) { this.blindSpotHitCount = blindSpotHitCount; }
    public String getSummaryMd() { return summaryMd; }
    public void setSummaryMd(String summaryMd) { this.summaryMd = summaryMd; }
    public String getQuizJson() { return quizJson; }
    public void setQuizJson(String quizJson) { this.quizJson = quizJson; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(OffsetDateTime createdAt) { this.createdAt = createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(OffsetDateTime updatedAt) { this.updatedAt = updatedAt; }
}
