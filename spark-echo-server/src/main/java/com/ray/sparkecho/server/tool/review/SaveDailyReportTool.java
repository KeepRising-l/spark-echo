package com.ray.sparkecho.server.tool.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.card.entity.DailyReviewReport;
import com.ray.sparkecho.server.card.mapper.DailyReviewReportMapper;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 后台复盘工具 5：结构化保存今日复盘总览 Markdown 与 3 道自测题（ON CONFLICT 覆盖更新当日日报）。
 */
public class SaveDailyReportTool implements AgentTool {

    private final Long userId;
    private final LocalDate reportDate;
    private final DailyReviewReportMapper reportMapper;
    private final ObjectMapper objectMapper;
    private final ReviewRunStats stats;

    public SaveDailyReportTool(
            Long userId,
            LocalDate reportDate,
            DailyReviewReportMapper reportMapper,
            ObjectMapper objectMapper,
            ReviewRunStats stats
    ) {
        this.userId = userId;
        this.reportDate = reportDate;
        this.reportMapper = reportMapper;
        this.objectMapper = objectMapper;
        this.stats = stats;
    }

    @Override
    public String name() {
        return "save_daily_report";
    }

    @Override
    public String description() {
        return "处理完所有待复盘会话后最后调用一次，将今日复盘总览 Markdown 和 3 道带答案解析的自测题结构化落库。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        Map<String, Object> quizItem = Map.of(
                "type", "object",
                "properties", Map.of(
                        "question", Map.of("type", "string", "description", "自测题干"),
                        "answer", Map.of("type", "string", "description", "简洁参考答案"),
                        "explanation", Map.of("type", "string", "description", "一句话原理或易错点解析")
                ),
                "required", List.of("question", "answer", "explanation")
        );
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "summaryMd", Map.of("type", "string", "description", "今日学习复盘总览（Markdown，突出新收获与老盲区提醒）"),
                        "quizList", Map.of("type", "array", "items", quizItem, "description", "1~3 道紧扣今日核心知识点的自测题")
                ),
                "required", List.of("summaryMd", "quizList")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        String summaryMd = arguments.path("summaryMd").asText("").trim();
        JsonNode quizNode = arguments.path("quizList");
        if (summaryMd.isEmpty()) {
            throw new IllegalArgumentException("summaryMd 不能为空");
        }

        List<Map<String, String>> quizList = new ArrayList<>();
        if (quizNode.isArray()) {
            for (JsonNode q : quizNode) {
                String question = q.path("question").asText("").trim();
                String answer = q.path("answer").asText("").trim();
                String explanation = q.path("explanation").asText("").trim();
                if (!question.isEmpty() && !answer.isEmpty()) {
                    Map<String, String> item = new LinkedHashMap<>();
                    item.put("question", question);
                    item.put("answer", answer);
                    item.put("explanation", explanation);
                    quizList.add(item);
                }
            }
        }

        DailyReviewReport report = new DailyReviewReport();
        report.setUserId(userId);
        report.setReportDate(reportDate);
        report.setTotalSessions(stats.getTotalSessions());
        report.setNewCardCount(stats.getNewCardCount());
        report.setBlindSpotHitCount(stats.getBlindSpotHitCount());
        report.setSummaryMd(summaryMd);
        report.setQuizJson(objectMapper.writeValueAsString(quizList));
        reportMapper.upsert(report);
        stats.markReportSaved();

        return objectMapper.writeValueAsString(Map.of(
                "reportDate", reportDate.toString(),
                "totalSessions", stats.getTotalSessions(),
                "newCardCount", stats.getNewCardCount(),
                "blindSpotHitCount", stats.getBlindSpotHitCount(),
                "quizCount", quizList.size()
        ));
    }
}
