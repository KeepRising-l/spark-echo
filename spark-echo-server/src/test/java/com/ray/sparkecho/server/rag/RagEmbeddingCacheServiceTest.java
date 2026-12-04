package com.ray.sparkecho.server.rag;

import com.ray.sparkecho.server.config.SparkEchoProperties;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RagEmbeddingCacheServiceTest {

    @Test
    void buildKeyIsolatesDifferentModelsAndNormalizesWhitespace() throws Exception {
        SparkEchoProperties props1 = new SparkEchoProperties();
        props1.getEmbedding().setModel("text-embedding-v3");
        props1.getEmbedding().setDimensions(1024);

        SparkEchoProperties props2 = new SparkEchoProperties();
        props2.getEmbedding().setModel("text-embedding-3-small");
        props2.getEmbedding().setDimensions(1536);

        RagEmbeddingCacheService s1 = new RagEmbeddingCacheService(null, props1);
        RagEmbeddingCacheService s2 = new RagEmbeddingCacheService(null, props2);

        assertEquals(s1.buildKey("  Spring   Cache "), s1.buildKey("spring cache"));
        assertNotEquals(s1.buildKey("spring cache"), s2.buildKey("spring cache"));
    }

    @Test
    void getParsesCachedVectorAndDegradesGracefullyWhenRedisDown() {
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenReturn("[0.25,0.5,-0.75]");

        RagEmbeddingCacheService service = new RagEmbeddingCacheService(redisTemplate, new SparkEchoProperties());
        Optional<float[]> hit = service.get("pgvector");
        assertTrue(hit.isPresent());
        assertArrayEquals(new float[]{0.25f, 0.5f, -0.75f}, hit.get(), 1e-6f);

        when(valueOps.get(anyString())).thenThrow(new RuntimeException("Redis connection refused"));
        assertTrue(service.get("pgvector").isEmpty());
    }
}
