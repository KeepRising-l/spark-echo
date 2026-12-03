package com.ray.sparkecho.server.review;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 后台复盘 Redis 分布式锁（lock:review:{userId}:{bizDate}）：
 * 加锁用 SET NX EX，解锁用 Lua 校验 value 后删除，避免误删已过期被他人抢占的锁。
 */
@Service
public class ReviewLockService {

    private static final Logger log = LoggerFactory.getLogger(ReviewLockService.class);
    private static final String LOCK_PREFIX = "lock:review:";

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final SparkEchoProperties properties;

    public ReviewLockService(StringRedisTemplate redisTemplate, SparkEchoProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    public Optional<String> tryLock(Long userId, LocalDate bizDate) {
        String key = lockKey(userId, bizDate);
        String token = UUID.randomUUID().toString();
        Duration ttl = Duration.ofSeconds(Math.max(30, properties.getReview().getLockTtlSeconds()));
        Boolean ok = redisTemplate.opsForValue().setIfAbsent(key, token, ttl);
        return Boolean.TRUE.equals(ok) ? Optional.of(token) : Optional.empty();
    }

    public void unlock(Long userId, LocalDate bizDate, String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        try {
            redisTemplate.execute(UNLOCK_SCRIPT, List.of(lockKey(userId, bizDate)), token);
        } catch (Exception ex) {
            log.warn("释放复盘分布式锁异常 (userId={}, date={}): {}", userId, bizDate, ex.getMessage());
        }
    }

    static String lockKey(Long userId, LocalDate bizDate) {
        return LOCK_PREFIX + userId + ":" + bizDate;
    }
}
