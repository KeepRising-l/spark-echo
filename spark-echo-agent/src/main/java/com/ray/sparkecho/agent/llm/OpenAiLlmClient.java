package com.ray.sparkecho.agent.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.agent.model.ToolCall;
import com.ray.sparkecho.agent.tool.AgentTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * OpenAI 兼容协议 HTTP/SSE 客户端：
 * 1) 实时流式透出文本 delta；
 * 2) 按 index 增量拼装分片下发的 tool_calls；
 * 3) 对 HTTP 429 / 5xx 及网络抖动执行指数退避重试。
 */
public class OpenAiLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiLlmClient.class);

    private final LlmConfig config;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public OpenAiLlmClient(LlmConfig config) {
        this(config, HttpClient.newBuilder().connectTimeout(config.timeout()).build(), new ObjectMapper());
    }

    public OpenAiLlmClient(LlmConfig config, HttpClient httpClient, ObjectMapper objectMapper) {
        this.config = config;
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
    }

    @Override
    public LlmResponse chatStream(
            List<AgentMessage> messages,
            List<AgentTool> tools,
            Consumer<String> onTextDelta
    ) {
        String requestJson = buildRequestJson(messages, tools);
        URI endpoint = URI.create(trimTrailingSlash(config.baseUrl()) + "/chat/completions");

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(endpoint)
                .timeout(config.timeout())
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8));
        if (config.apiKey() != null && !config.apiKey().isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + config.apiKey());
        }
        HttpRequest request = reqBuilder.build();

        int maxAttempts = config.maxRetries() + 1;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            try {
                // 使用 InputStream 逐行读取 SSE，避免等整段响应结束
                HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
                int status = response.statusCode();
                if (status == 200) {
                    try (BufferedReader reader = new BufferedReader(
                            new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
                        return parseSseLines(reader.lines(), onTextDelta);
                    }
                }
                String errBody = readErrorBody(response.body());
                if (isRetryableStatus(status) && attempt < maxAttempts - 1) {
                    long backoffMs = config.initialBackoffMs() * (1L << attempt);
                    log.warn("LLM HTTP {} (第 {}/{} 次)，{}ms 后重试: {}", status, attempt + 1, maxAttempts, backoffMs, errBody);
                    sleepBackoff(backoffMs);
                    continue;
                }
                throw new LlmException("LLM 接口返回错误 HTTP " + status + ": " + errBody, status);
            } catch (IOException ex) {
                if (attempt < maxAttempts - 1) {
                    long backoffMs = config.initialBackoffMs() * (1L << attempt);
                    log.warn("LLM 网络异常 (第 {}/{} 次)，{}ms 后重试: {}", attempt + 1, maxAttempts, backoffMs, ex.getMessage());
                    sleepBackoff(backoffMs);
                    continue;
                }
                throw new LlmException("LLM 网络请求失败: " + ex.getMessage(), 0, ex);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new LlmException("LLM 请求被中断", 0, ex);
            }
        }
        throw new LlmException("LLM 重试耗尽仍未成功", 0);
    }

    /**
     * 解析 OpenAI 兼容 SSE 流，按 index 增量拼接分片 tool_calls 并实时回调文本增量。
     */
    LlmResponse parseSseLines(Stream<String> lines, Consumer<String> onTextDelta) {
        StringBuilder contentBuilder = new StringBuilder();
        Map<Integer, ToolCallAcc> toolCallAccs = new TreeMap<>();
        String[] finishReasonHolder = {"stop"};
        int[] totalTokensHolder = {0};

        for (String rawLine : (Iterable<String>) lines::iterator) {
            if (rawLine == null || !rawLine.startsWith("data:")) {
                continue;
            }
            String data = rawLine.substring(5).trim();
            if (data.isEmpty()) {
                continue;
            }
            if ("[DONE]".equals(data)) {
                break;
            }
            try {
                JsonNode root = objectMapper.readTree(data);
                JsonNode usage = root.path("usage");
                if (usage.has("total_tokens")) {
                    totalTokensHolder[0] = usage.path("total_tokens").asInt(totalTokensHolder[0]);
                }
                JsonNode choices = root.path("choices");
                if (!choices.isArray() || choices.isEmpty()) {
                    continue;
                }
                JsonNode firstChoice = choices.get(0);
                if (firstChoice.hasNonNull("finish_reason")) {
                    finishReasonHolder[0] = firstChoice.path("finish_reason").asText();
                }
                JsonNode delta = firstChoice.path("delta");
                if (delta.hasNonNull("content")) {
                    String piece = delta.path("content").asText();
                    if (!piece.isEmpty()) {
                        contentBuilder.append(piece);
                        if (onTextDelta != null) {
                            onTextDelta.accept(piece);
                        }
                    }
                }
                // tool_calls 在流式下会拆成多包发送，按 index 拼回完整调用
                JsonNode deltaToolCalls = delta.path("tool_calls");
                if (deltaToolCalls.isArray()) {
                    for (JsonNode tcNode : deltaToolCalls) {
                        int index = tcNode.path("index").asInt(0);
                        ToolCallAcc acc = toolCallAccs.computeIfAbsent(index, k -> new ToolCallAcc());
                        if (tcNode.hasNonNull("id")) {
                            acc.id.append(tcNode.path("id").asText());
                        }
                        JsonNode fn = tcNode.path("function");
                        if (fn.hasNonNull("name")) {
                            acc.name.append(fn.path("name").asText());
                        }
                        if (fn.hasNonNull("arguments")) {
                            acc.arguments.append(fn.path("arguments").asText());
                        }
                    }
                }
            } catch (IOException ex) {
                log.debug("忽略无法解析的 SSE 片段: {}", data);
            }
        }

        List<ToolCall> toolCalls = new ArrayList<>(toolCallAccs.size());
        for (ToolCallAcc acc : toolCallAccs.values()) {
            String args = acc.arguments.isEmpty() ? "{}" : acc.arguments.toString();
            toolCalls.add(new ToolCall(acc.id.toString(), acc.name.toString(), args));
        }
        return new LlmResponse(contentBuilder.toString(), toolCalls, finishReasonHolder[0], totalTokensHolder[0]);
    }

    private String buildRequestJson(List<AgentMessage> messages, List<AgentTool> tools) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", config.model());
        body.put("stream", true);
        body.put("stream_options", Map.of("include_usage", true));
        body.put("messages", messages.stream().map(this::toOpenAiMessage).toList());
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools.stream().map(this::toOpenAiTool).toList());
        }
        try {
            return objectMapper.writeValueAsString(body);
        } catch (IOException ex) {
            throw new LlmException("序列化 LLM 请求失败: " + ex.getMessage(), 0, ex);
        }
    }

    private Map<String, Object> toOpenAiMessage(AgentMessage msg) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("role", msg.role().name().toLowerCase());
        if (msg.role() == AgentMessage.Role.ASSISTANT && !msg.toolCalls().isEmpty()) {
            map.put("content", msg.content().isEmpty() ? null : msg.content());
            List<Map<String, Object>> calls = new ArrayList<>(msg.toolCalls().size());
            for (ToolCall tc : msg.toolCalls()) {
                calls.add(Map.of(
                        "id", tc.id(),
                        "type", "function",
                        "function", Map.of("name", tc.name(), "arguments", tc.argumentsJson())
                ));
            }
            map.put("tool_calls", calls);
        } else {
            map.put("content", msg.content());
            if (msg.role() == AgentMessage.Role.TOOL && msg.toolCallId() != null) {
                map.put("tool_call_id", msg.toolCallId());
            }
        }
        return map;
    }

    private Map<String, Object> toOpenAiTool(AgentTool tool) {
        return Map.of(
                "type", "function",
                "function", Map.of(
                        "name", tool.name(),
                        "description", tool.description(),
                        "parameters", tool.parametersSchema()
                )
        );
    }

    private static boolean isRetryableStatus(int status) {
        return status == 429 || (status >= 500 && status <= 599);
    }

    private static String trimTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String readErrorBody(InputStream in) {
        try (in) {
            byte[] bytes = in.readNBytes(512);
            return new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return "<unreadable>";
        }
    }

    private static void sleepBackoff(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new LlmException("LLM 重试等待被中断", 0, ex);
        }
    }

    /**
     * 单个 tool_call 的流式分片累加器（按 SSE 返回的 index 一一对应）。
     */
    private static final class ToolCallAcc {
        final StringBuilder id = new StringBuilder();
        final StringBuilder name = new StringBuilder();
        final StringBuilder arguments = new StringBuilder();
    }
}
