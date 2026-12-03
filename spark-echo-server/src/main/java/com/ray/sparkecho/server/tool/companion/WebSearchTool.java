package com.ray.sparkecho.server.tool.companion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.tool.AgentTool;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 前台只读工具 3：联网搜索（支持 Tavily 与博查 Bocha，带 Redis 短缓存节省额度；未配置 Key 时不注册）。
 */
public class WebSearchTool implements AgentTool {

    private static final Logger log = LoggerFactory.getLogger(WebSearchTool.class);
    private static final String CACHE_PREFIX = "sparkecho:websearch:";
    private static final Duration CACHE_TTL = Duration.ofMinutes(30);

    private final SparkEchoProperties.WebSearch config;
    private final ObjectMapper objectMapper;
    private final StringRedisTemplate redisTemplate;
    private final HttpClient httpClient;

    public WebSearchTool(
            SparkEchoProperties.WebSearch config,
            ObjectMapper objectMapper,
            StringRedisTemplate redisTemplate
    ) {
        this.config = config;
        this.objectMapper = objectMapper;
        this.redisTemplate = redisTemplate;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    }

    @Override
    public String name() {
        return "web_search";
    }

    @Override
    public String description() {
        return "联网搜索最新技术文档、框架新版本特性或报错排查方案。"
                + "基础原理题不要滥用联网；仅当需要实时资料、最新版本信息或不确定事实时调用。";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of("type", "string", "description", "精炼的搜索关键词"),
                        "maxResults", Map.of("type", "integer", "description", "返回条数，默认 4，最大 6")
                ),
                "required", List.of("query")
        );
    }

    @Override
    public String execute(JsonNode arguments) throws Exception {
        String query = arguments.path("query").asText("").trim();
        if (query.isEmpty()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        int maxResults = Math.min(Math.max(arguments.path("maxResults").asInt(4), 1), 6);

        // 先查 Redis 短缓存，避免重复查询消耗搜索额度
        String cacheKey = CACHE_PREFIX + sha256(config.getProvider() + ":" + maxResults + ":" + query);
        String cached = readCacheSafely(cacheKey);
        if (cached != null) {
            return cached;
        }

        String resultJson = "bocha".equalsIgnoreCase(config.getProvider())
                ? searchBocha(query, maxResults)
                : searchTavily(query, maxResults);

        writeCacheSafely(cacheKey, resultJson);
        return resultJson;
    }

    private String searchTavily(String query, int maxResults) throws Exception {
        Map<String, Object> body = Map.of(
                "api_key", config.getApiKey(),
                "query", query,
                "max_results", maxResults,
                "search_depth", "basic"
        );
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.tavily.com/search"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("Tavily 搜索失败 HTTP " + resp.statusCode());
        }
        JsonNode results = objectMapper.readTree(resp.body()).path("results");
        List<Map<String, String>> items = new ArrayList<>();
        if (results.isArray()) {
            for (JsonNode item : results) {
                Map<String, String> row = new LinkedHashMap<>();
                row.put("title", item.path("title").asText(""));
                row.put("url", item.path("url").asText(""));
                row.put("snippet", truncate(item.path("content").asText(""), 320));
                items.add(row);
            }
        }
        return objectMapper.writeValueAsString(items);
    }

    private String searchBocha(String query, int maxResults) throws Exception {
        Map<String, Object> body = Map.of(
                "query", query,
                "count", maxResults,
                "summary", true
        );
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.bochaai.com/v1/web-search"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + config.getApiKey())
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() != 200) {
            throw new IllegalStateException("Bocha 搜索失败 HTTP " + resp.statusCode());
        }
        JsonNode values = objectMapper.readTree(resp.body()).path("data").path("webPages").path("value");
        List<Map<String, String>> items = new ArrayList<>();
        if (values.isArray()) {
            for (JsonNode item : values) {
                Map<String, String> row = new LinkedHashMap<>();
                row.put("title", item.path("name").asText(""));
                row.put("url", item.path("url").asText(""));
                String snippet = item.path("summary").asText(item.path("snippet").asText(""));
                row.put("snippet", truncate(snippet, 320));
                items.add(row);
            }
        }
        return objectMapper.writeValueAsString(items);
    }

    private String readCacheSafely(String key) {
        if (redisTemplate == null) {
            return null;
        }
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (Exception ex) {
            log.debug("读取联网搜索缓存失败（跳过缓存）: {}", ex.getMessage());
            return null;
        }
    }

    private void writeCacheSafely(String key, String value) {
        if (redisTemplate == null) {
            return;
        }
        try {
            redisTemplate.opsForValue().set(key, value, CACHE_TTL);
        } catch (Exception ex) {
            log.debug("写入联网搜索缓存失败: {}", ex.getMessage());
        }
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }

    private static String sha256(String input) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8))).substring(0, 24);
    }
}
