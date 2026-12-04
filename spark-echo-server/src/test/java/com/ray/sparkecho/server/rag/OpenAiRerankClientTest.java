package com.ray.sparkecho.server.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OpenAiRerankClientTest {

    @Test
    void rerankParsesIndexAndRelevanceScoresAndFiltersOutOfBounds() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/rerank", exchange -> {
            String body = """
                    {
                      "results": [
                        { "index": 1, "relevance_score": 0.94 },
                        { "index": 0, "relevance_score": 0.31 },
                        { "index": 99, "relevance_score": 0.99 }
                      ]
                    }
                    """;
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            SparkEchoProperties props = new SparkEchoProperties();
            props.getRerank().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            props.getRerank().setApiKey("test-key");
            props.getRerank().setTimeoutMs(1000);

            OpenAiRerankClient client = new OpenAiRerankClient(props, new ObjectMapper());
            List<RerankClient.RerankScore> scores = client.rerank("锁", List.of("doc0", "doc1"), 2);

            assertEquals(2, scores.size());
            assertEquals(1, scores.get(0).index());
            assertEquals(0.94, scores.get(0).relevanceScore(), 1e-6);
            assertEquals(0, scores.get(1).index());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rerankThrowsOnTimeout() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/rerank", exchange -> {
            try {
                Thread.sleep(600);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            SparkEchoProperties props = new SparkEchoProperties();
            props.getRerank().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            props.getRerank().setApiKey("test-key");
            props.getRerank().setTimeoutMs(150);

            OpenAiRerankClient client = new OpenAiRerankClient(props, new ObjectMapper());
            assertThrows(IllegalStateException.class, () -> client.rerank("锁", List.of("doc0"), 1));
        } finally {
            server.stop(0);
        }
    }
}
