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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAI 兼容 /embeddings 客户端（适配 DashScope text-embedding-v3 / OpenAI text-embedding-3-small 等）。
 */
@Component
public class OpenAiEmbeddingClient implements EmbeddingClient {

    private final SparkEchoProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiEmbeddingClient(SparkEchoProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    @Override
    public boolean isConfigured() {
        String key = properties.getEmbedding().getApiKey();
        return key != null && !key.isBlank();
    }

    @Override
    public float[] embed(String text) {
        if (!isConfigured()) {
            throw new IllegalStateException("未配置 sparkecho.embedding.api-key");
        }
        SparkEchoProperties.Embedding cfg = properties.getEmbedding();
        String baseUrl = cfg.getBaseUrl().endsWith("/")
                ? cfg.getBaseUrl().substring(0, cfg.getBaseUrl().length() - 1)
                : cfg.getBaseUrl();

        // 1. 组装 OpenAI /embeddings 请求 JSON（含模型名、待向量化文本、可选维度）
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.getModel());
        body.put("input", text);
        if (cfg.getDimensions() > 0) {
            body.put("dimensions", cfg.getDimensions());
        }

        try {
            // 2. 发送 POST 请求到外部 Embedding 服务
            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/embeddings"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + cfg.getApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Embedding 接口返回 HTTP " + response.statusCode() + ": " + response.body());
            }

            // 3. 解析响应体里的 data[0].embedding 浮点数组并返回
            JsonNode embeddingNode = objectMapper.readTree(response.body())
                    .path("data").path(0).path("embedding");
            if (!embeddingNode.isArray() || embeddingNode.isEmpty()) {
                throw new IllegalStateException("Embedding 响应缺少向量数组");
            }
            float[] vector = new float[embeddingNode.size()];
            for (int i = 0; i < embeddingNode.size(); i++) {
                vector[i] = (float) embeddingNode.get(i).asDouble();
            }
            return vector;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Embedding 请求被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("Embedding 请求失败: " + ex.getMessage(), ex);
        }
    }
}
