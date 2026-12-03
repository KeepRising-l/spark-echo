package com.ray.sparkecho.server.card;

import com.ray.sparkecho.server.card.entity.DailyReviewReport;
import com.ray.sparkecho.server.card.mapper.DailyReviewReportMapper;
import com.ray.sparkecho.server.common.ApiResponse;
import com.ray.sparkecho.server.common.UserContext;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 每日复盘日报与自测题接口。
 */
@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private final DailyReviewReportMapper reportMapper;

    public ReportController(DailyReviewReportMapper reportMapper) {
        this.reportMapper = reportMapper;
    }

    @GetMapping("/daily")
    public ApiResponse<DailyReviewReport> getDailyReport(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        LocalDate target = date == null ? LocalDate.now() : date;
        return ApiResponse.ok(reportMapper.findByUserAndDate(UserContext.getUserId(), target));
    }

    @GetMapping("/recent")
    public ApiResponse<List<DailyReviewReport>> listRecent(@RequestParam(defaultValue = "14") int limit) {
        return ApiResponse.ok(reportMapper.listRecentByUser(UserContext.getUserId(), Math.min(Math.max(limit, 1), 30)));
    }
}
