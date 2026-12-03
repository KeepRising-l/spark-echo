package com.ray.sparkecho.server.review;

import com.ray.sparkecho.server.chat.mapper.ChatSessionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * 凌晨定时复盘调度器：轻量扫描有 review_status=0 待复盘会话的用户并投递 MQ，绝不阻塞主线程。
 */
@Component
public class DailyReviewScheduler {

    private static final Logger log = LoggerFactory.getLogger(DailyReviewScheduler.class);

    private final ChatSessionMapper sessionMapper;
    private final ReviewService reviewService;

    public DailyReviewScheduler(ChatSessionMapper sessionMapper, ReviewService reviewService) {
        this.sessionMapper = sessionMapper;
        this.reviewService = reviewService;
    }

    @Scheduled(cron = "${sparkecho.review.cron:0 0 2 * * ?}")
    public void scheduleDailyReviews() {
        List<Long> userIds = sessionMapper.findDistinctPendingUserIds();
        if (userIds.isEmpty()) {
            return;
        }
        LocalDate bizDate = LocalDate.now();
        log.info("凌晨定时复盘扫描到 {} 位有待复盘会话的用户，开始投递 MQ", userIds.size());
        for (Long userId : userIds) {
            try {
                reviewService.triggerScheduled(userId, bizDate);
            } catch (Exception ex) {
                log.error("投递用户 {} 定时复盘任务失败", userId, ex);
            }
        }
    }
}
