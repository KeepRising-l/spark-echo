package com.ray.sparkecho.server.tool.review;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 单次后台复盘任务的运行统计，在 5 个后台工具间共享，供 save_daily_report 写入准确指标。
 */
public class ReviewRunStats {

    private final int totalSessions;
    private int newCardCount;
    private int blindSpotHitCount;
    private int ignoredSessionCount;
    private boolean reportSaved;
    private final Set<Long> handledSessionIds = new LinkedHashSet<>();

    public ReviewRunStats(int totalSessions, int preFilteredIgnoredCount) {
        this.totalSessions = totalSessions;
        this.ignoredSessionCount = preFilteredIgnoredCount;
    }

    public int getTotalSessions() { return totalSessions; }
    public int getNewCardCount() { return newCardCount; }
    public int getBlindSpotHitCount() { return blindSpotHitCount; }
    public int getIgnoredSessionCount() { return ignoredSessionCount; }
    public boolean isReportSaved() { return reportSaved; }
    public Set<Long> getHandledSessionIds() { return handledSessionIds; }

    public void recordNewCard(Iterable<Long> sessionIds) {
        newCardCount++;
        sessionIds.forEach(handledSessionIds::add);
    }

    public void recordMergedCard(Iterable<Long> sessionIds) {
        blindSpotHitCount++;
        sessionIds.forEach(handledSessionIds::add);
    }

    public void recordIgnored(Iterable<Long> sessionIds) {
        for (Long id : sessionIds) {
            if (handledSessionIds.add(id)) {
                ignoredSessionCount++;
            }
        }
    }

    public void markReportSaved() {
        this.reportSaved = true;
    }
}
