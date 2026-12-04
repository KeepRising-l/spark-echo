package com.ray.sparkecho.server.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 兼容 SiliconFlow / Jina / vLLM 标准 /rerank 协议的轻量化精排客户端。
 */
@Component
public class OpenAiRerankClient implements RerankClient {

    private final SparkEchoProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiRerankClient(SparkEchoProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    @Override
    public boolean isConfigured() {
        String key = properties.getRerank().getApiKey();
        return key != null && !key.isBlank();
    }

    @Override
    public List<RerankScore> rerank(String query, List<String> documents, int topN) {
        if (!isConfigured() || documents == null || documents.isEmpty()) {
            return List.of();
        }
        SparkEchoProperties.Rerank cfg = properties.getRerank();
        String baseUrl = cfg.getBaseUrl().endsWith("/")
                ? cfg.getBaseUrl().substring(0, cfg.getBaseUrl().length() - 1)
                : cfg.getBaseUrl();

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.getModel());
        body.put("query", query);
        body.put("documents", documents);
        body.put("top_n", Math.min(Math.max(1, topN), documents.size()));

        try {
            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/rerank"))
                    .timeout(Duration.ofMillis(Math.max(150, cfg.getTimeoutMs())))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + cfg.getApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Rerank 接口返回 HTTP " + response.statusCode() + ": " + response.body());
            }

            JsonNode results = objectMapper.readTree(response.body()).path("results");
            if (!results.isArray()) {
                return List.of();
            }
            List<RerankScore> scores = new ArrayList<>(results.size());
            for (JsonNode item : results) {
                int idx = item.path("index").asInt(-1);
                double score = item.path("relevance_score").asDouble(0.0);
                if (idx >= 0 && idx < documents.size()) {
                    scores.add(new RerankScore(idx, score));
                }
            }
            return scores;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Rerank 请求被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("Rerank 请求失败: " + ex.getMessage(), ex);
        }
    }
}
