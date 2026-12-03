package com.ray.sparkecho.server.review;

import com.ray.sparkecho.server.common.ApiResponse;
import com.ray.sparkecho.server.common.UserContext;
import com.ray.sparkecho.server.review.dto.ReviewTriggerRequest;
import com.ray.sparkecho.server.review.entity.ReviewTask;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 后台复盘触发与任务状态查询接口。
 */
@RestController
@RequestMapping("/api/review")
public class ReviewController {

    private final ReviewService reviewService;

    public ReviewController(ReviewService reviewService) {
        this.reviewService = reviewService;
    }

    @PostMapping("/trigger")
    public ApiResponse<ReviewTask> trigger(@RequestBody(required = false) ReviewTriggerRequest request) {
        LocalDate bizDate = request == null ? null : request.bizDate();
        return ApiResponse.ok(reviewService.triggerManual(UserContext.getUserId(), bizDate));
    }

    @GetMapping("/tasks/{id}")
    public ApiResponse<ReviewTask> getTask(@PathVariable("id") Long taskId) {
        return ApiResponse.ok(reviewService.getTask(UserContext.getUserId(), taskId));
    }

    @GetMapping("/tasks")
    public ApiResponse<List<ReviewTask>> listTasks(@RequestParam(defaultValue = "10") int limit) {
        return ApiResponse.ok(reviewService.listRecentTasks(UserContext.getUserId(), limit));
    }
}
