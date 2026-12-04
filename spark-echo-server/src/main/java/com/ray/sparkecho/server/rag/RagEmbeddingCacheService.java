package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Optional;

/**
 * RAG 查询向量 Redis 短期缓存：
 * 1) Key 绑定 model + dimensions + 归一化 query 的 SHA-256，切换向量模型绝不串台；
 * 2) Redis 故障或未启用时静默降级返回 empty，永不阻塞正常检索。
 */
@Service
public class RagEmbeddingCacheService {

    private static final Logger log = LoggerFactory.getLogger(RagEmbeddingCacheService.class);
    private static final String KEY_PREFIX = "sparkecho:rag:emb:";

    private final StringRedisTemplate redisTemplate;
    private final SparkEchoProperties properties;

    public RagEmbeddingCacheService(StringRedisTemplate redisTemplate, SparkEchoProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    public Optional<float[]> get(String query) {
        if (redisTemplate == null || query == null || query.isBlank()) {
            return Optional.empty();
        }
        try {
            String raw = redisTemplate.opsForValue().get(buildKey(query));
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(parseVector(raw));
        } catch (Exception ex) {
            log.debug("读取 Redis Query 向量缓存失败，降级直调 Embedding API: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public void put(String query, float[] vector) {
        if (redisTemplate == null || query == null || query.isBlank() || vector == null || vector.length == 0) {
            return;
        }
        try {
            long ttlSec = Math.max(60, properties.getEmbedding().getCacheTtlSeconds());
            redisTemplate.opsForValue().set(
                    buildKey(query),
                    RagSearchService.toPgVectorLiteral(vector),
                    Duration.ofSeconds(ttlSec)
            );
        } catch (Exception ex) {
            log.debug("写入 Redis Query 向量缓存失败，静默忽略: {}", ex.getMessage());
        }
    }

    String buildKey(String query) throws Exception {
        SparkEchoProperties.Embedding cfg = properties.getEmbedding();
        String normalized = query.trim().replaceAll("\\s+", " ").toLowerCase();
        String fingerprint = cfg.getModel() + "|" + cfg.getDimensions() + "|" + normalized;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        String hash = HexFormat.of().formatHex(md.digest(fingerprint.getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        return KEY_PREFIX + hash;
    }

    static float[] parseVector(String literal) {
        String trimmed = literal.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty()) {
            return new float[0];
        }
        String[] parts = trimmed.split(",");
        float[] result = new float[parts.length];
        for (int i = 0; i < parts.length; i++) {
            result[i] = Float.parseFloat(parts[i].trim());
        }
        return result;
    }
}
