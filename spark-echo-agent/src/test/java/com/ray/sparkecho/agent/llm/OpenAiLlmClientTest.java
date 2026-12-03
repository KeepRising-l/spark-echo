package com.ray.sparkecho.agent.llm;

import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiLlmClientTest {

    @Test
    void parseSseLinesStitchesFragmentedToolCallsAndUsage() {
        OpenAiLlmClient client = new OpenAiLlmClient(LlmConfig.of("http://localhost", "k", "deepseek-chat"));
        Stream<String> sse = Stream.of(
                "data: {\"choices\":[{\"delta\":{\"content\":\"先查一下\"}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_abc\",\"function\":{\"name\":\"search_\",\"arguments\":\"{\\\"qu\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"name\":\"cards\",\"arguments\":\"ery\\\":\\\"pgvector\\\"}\"}}]}}]}",
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}",
                "data: {\"choices\":[],\"usage\":{\"total_tokens\":321}}",
                "data: [DONE]"
        );

        List<String> deltas = new ArrayList<>();
        LlmResponse resp = client.parseSseLines(sse, deltas::add);

        assertEquals(List.of("先查一下"), deltas);
        assertEquals("先查一下", resp.content());
        assertEquals("tool_calls", resp.finishReason());
        assertEquals(321, resp.totalTokens());
        assertEquals(1, resp.toolCalls().size());
        assertEquals("call_abc", resp.toolCalls().get(0).id());
        assertEquals("search_cards", resp.toolCalls().get(0).name());
        assertEquals("{\"query\":\"pgvector\"}", resp.toolCalls().get(0).argumentsJson());
    }

    @Test
    void chatStreamRetriesOn429And503ThenSucceeds() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            int n = attempts.incrementAndGet();
            if (n == 1) {
                byte[] body = "rate limited".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            if (n == 2) {
                byte[] body = "upstream busy".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(503, body.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(body);
                }
                return;
            }
            String sseBody = """
                    data: {"choices":[{"delta":{"content":"恢复"}}]}

                    data: {"choices":[{"delta":{"content":"成功"}}]}

                    data: {"choices":[],"usage":{"total_tokens":42}}

                    data: [DONE]
                    """;
            byte[] bytes = sseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            LlmConfig config = new LlmConfig(baseUrl, "test-key", "test-model", Duration.ofSeconds(5), 3, 20L);
            OpenAiLlmClient client = new OpenAiLlmClient(config);

            StringBuilder streamed = new StringBuilder();
            LlmResponse resp = client.chatStream(List.of(AgentMessage.user("hi")), List.of(), streamed::append);

            assertEquals(3, attempts.get());
            assertEquals("恢复成功", streamed.toString());
            assertEquals("恢复成功", resp.content());
            assertEquals(42, resp.totalTokens());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void chatStreamFailsFastOn401WithoutRetry() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            attempts.incrementAndGet();
            byte[] body = "invalid api key".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            LlmConfig config = new LlmConfig(baseUrl, "bad-key", "test-model", Duration.ofSeconds(5), 3, 20L);
            OpenAiLlmClient client = new OpenAiLlmClient(config);

            LlmException ex = assertThrows(LlmException.class, () ->
                    client.chatStream(List.of(AgentMessage.user("hi")), List.of(), null)
            );
            assertEquals(401, ex.getStatusCode());
            assertEquals(1, attempts.get());
            assertTrue(ex.getMessage().contains("401"));
        } finally {
            server.stop(0);
        }
    }
}
