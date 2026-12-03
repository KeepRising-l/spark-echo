package com.ray.sparkecho.server.card.mapper;

import com.ray.sparkecho.server.card.entity.DailyReviewReport;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface DailyReviewReportMapper {

    // 同日多次复盘时幂等增量覆盖：累加会话/卡片计数并刷新总览与自测题
    @Insert("""
            INSERT INTO daily_review_report (
                user_id, report_date, total_sessions, new_card_count, blind_spot_hit_count, summary_md, quiz_json
            )
            VALUES (
                #{userId}, #{reportDate}, #{totalSessions}, #{newCardCount}, #{blindSpotHitCount},
                #{summaryMd}, CAST(#{quizJson} AS jsonb)
            )
            ON CONFLICT (user_id, report_date) DO UPDATE SET
                total_sessions = daily_review_report.total_sessions + EXCLUDED.total_sessions,
                new_card_count = daily_review_report.new_card_count + EXCLUDED.new_card_count,
                blind_spot_hit_count = daily_review_report.blind_spot_hit_count + EXCLUDED.blind_spot_hit_count,
                summary_md = EXCLUDED.summary_md,
                quiz_json = EXCLUDED.quiz_json,
                updated_at = NOW()
            """)
    int upsert(DailyReviewReport report);

    @Select("""
            SELECT id, user_id, report_date, total_sessions, new_card_count, blind_spot_hit_count,
                   summary_md, quiz_json::text AS quiz_json, created_at, updated_at
            FROM daily_review_report
            WHERE user_id = #{userId} AND report_date = #{reportDate}
            """)
    DailyReviewReport findByUserAndDate(@Param("userId") Long userId, @Param("reportDate") LocalDate reportDate);

    @Select("""
            SELECT id, user_id, report_date, total_sessions, new_card_count, blind_spot_hit_count,
                   summary_md, quiz_json::text AS quiz_json, created_at, updated_at
            FROM daily_review_report
            WHERE user_id = #{userId}
            ORDER BY report_date DESC
            LIMIT #{limit}
            """)
    List<DailyReviewReport> listRecentByUser(@Param("userId") Long userId, @Param("limit") int limit);
}
