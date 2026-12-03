package com.ray.sparkecho.server.chat;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Optional;

/**
 * 前台伴学 Redis 服务：
 * 1) 按 userId + 当天日期统计每日 Token 消耗，实现防刷限流；
 * 2) 对简短高频划词翻译/概念问答做短时缓存，命中直接秒回省 Token。
 */
@Service
public class ChatRedisService {

    private static final Logger log = LoggerFactory.getLogger(ChatRedisService.class);
    private static final DateTimeFormatter DAY_FMT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final String TOKEN_KEY_PREFIX = "sparkecho:token:";
    private static final String HOT_CACHE_PREFIX = "sparkecho:hotcache:";

    private final StringRedisTemplate redisTemplate;
    private final SparkEchoProperties properties;

    public ChatRedisService(StringRedisTemplate redisTemplate, SparkEchoProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    // 1. 校验用户今天消耗的 Token 是否已达上限；若 Redis 临时不可用，降级放行不阻塞前台正常提问
    public boolean isDailyTokenLimitExceeded(Long userId, int dailyLimit) {
        if (dailyLimit <= 0) {
            return false;
        }
        try {
            String val = redisTemplate.opsForValue().get(tokenKey(userId));
            long used = val == null ? 0L : Long.parseLong(val);
            return used >= dailyLimit;
        } catch (Exception ex) {
            log.warn("检查 Redis 每日 Token 额度失败，降级放行: {}", ex.getMessage());
            return false;
        }
    }

    // 2. 本轮回答结束后，用 Redis INCRBY 原子累加当天 Token 消耗，并设 48 小时过期自动清理旧 Key
    public void addTokenUsage(Long userId, int tokens) {
        if (tokens <= 0) {
            return;
        }
        try {
            String key = tokenKey(userId);
            redisTemplate.opsForValue().increment(key, tokens);
            redisTemplate.expire(key, Duration.ofHours(48));
        } catch (Exception ex) {
            log.warn("累加 Redis 每日 Token 用量失败: {}", ex.getMessage());
        }
    }

    // 3. 查简短高频划词缓存（用 SHA-256 哈希做 Key，避免原文太长或含特殊字符污染 Redis Key）
    public Optional<String> getHotAnswer(String selectedText, String question) {
        try {
            String key = hotCacheKey(selectedText, question);
            return Optional.ofNullable(redisTemplate.opsForValue().get(key));
        } catch (Exception ex) {
            log.debug("读取 Redis 高频划词缓存失败: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public void putHotAnswer(String selectedText, String question, String answer) {
        if (answer == null || answer.isBlank()) {
            return;
        }
        try {
            String key = hotCacheKey(selectedText, question);
            Duration ttl = Duration.ofSeconds(Math.max(60, properties.getChat().getHotCacheTtlSeconds()));
            redisTemplate.opsForValue().set(key, answer, ttl);
        } catch (Exception ex) {
            log.debug("写入 Redis 高频划词缓存失败: {}", ex.getMessage());
        }
    }

    private static String tokenKey(Long userId) {
        return TOKEN_KEY_PREFIX + userId + ":" + LocalDate.now().format(DAY_FMT);
    }

    private static String hotCacheKey(String selectedText, String question) throws Exception {
        String safeSelected = selectedText == null ? "" : selectedText.trim();
        String safeQuestion = question == null ? "" : question.trim();
        String normalized = safeSelected + "\n---\n" + safeQuestion;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        String hash = HexFormat.of().formatHex(md.digest(normalized.getBytes(StandardCharsets.UTF_8))).substring(0, 24);
        return HOT_CACHE_PREFIX + hash;
    }
}
