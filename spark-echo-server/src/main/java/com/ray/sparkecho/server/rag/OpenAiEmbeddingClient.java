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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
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
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    public boolean isConfigured() {
        String key = properties.getEmbedding().getApiKey();
        return key != null && !key.isBlank();
    }

    @Override
    public float[] embed(String text) {
        List<float[]> batch = embedBatch(List.of(text));
        return batch.get(0);
    }

    @Override
    public List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        if (!isConfigured()) {
            throw new IllegalStateException("未配置 sparkecho.embedding.api-key");
        }
        SparkEchoProperties.Embedding cfg = properties.getEmbedding();
        String baseUrl = cfg.getBaseUrl().endsWith("/")
                ? cfg.getBaseUrl().substring(0, cfg.getBaseUrl().length() - 1)
                : cfg.getBaseUrl();

        // 1. 一次 HTTP 批量向量化多条切片（OpenAI / DashScope 均原生支持 input 数组）
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.getModel());
        body.put("input", texts.size() == 1 ? texts.get(0) : texts);
        if (cfg.getDimensions() > 0) {
            body.put("dimensions", cfg.getDimensions());
        }

        try {
            String json = objectMapper.writeValueAsString(body);
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/embeddings"))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + cfg.getApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Embedding 接口返回 HTTP " + response.statusCode() + ": " + response.body());
            }

            JsonNode dataNode = objectMapper.readTree(response.body()).path("data");
            if (!dataNode.isArray() || dataNode.size() != texts.size()) {
                throw new IllegalStateException("Embedding 响应数组数量异常，期望 " + texts.size() + " 实际 " + dataNode.size());
            }

            // 按协议返回的 index 排序，防止上游乱序返回导致切片与向量错位
            List<JsonNode> ordered = new ArrayList<>(dataNode.size());
            dataNode.forEach(ordered::add);
            ordered.sort(Comparator.comparingInt(n -> n.path("index").asInt(0)));

            List<float[]> vectors = new ArrayList<>(ordered.size());
            for (JsonNode item : ordered) {
                JsonNode emb = item.path("embedding");
                if (!emb.isArray() || emb.isEmpty()) {
                    throw new IllegalStateException("Embedding 响应缺少向量数组");
                }
                float[] vector = new float[emb.size()];
                for (int i = 0; i < emb.size(); i++) {
                    vector[i] = (float) emb.get(i).asDouble();
                }
                vectors.add(vector);
            }
            return vectors;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Embedding 请求被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("Embedding 请求失败: " + ex.getMessage(), ex);
        }
    }
}
