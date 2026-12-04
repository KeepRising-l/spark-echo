package com.ray.sparkecho.server.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.server.config.SparkEchoProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OpenAiEmbeddingClientTest {

    @Test
    void embedBatchSendsSingleRequestAndSortsVectorsByProtocolIndex() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            // 故意乱序返回 index=1 在 index=0 之前，验证客户端严格按 index 还原切片顺序
            String body = """
                    {
                      "data": [
                        { "index": 1, "embedding": [0.9, 0.8] },
                        { "index": 0, "embedding": [0.1, 0.2] }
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
            props.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            props.getEmbedding().setApiKey("test-key");
            props.getEmbedding().setModel("test-emb");
            props.getEmbedding().setDimensions(2);

            OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(props, new ObjectMapper());
            List<float[]> vectors = client.embedBatch(List.of("chunk-0", "chunk-1"));

            assertEquals(2, vectors.size());
            assertArrayEquals(new float[]{0.1f, 0.2f}, vectors.get(0), 1e-6f);
            assertArrayEquals(new float[]{0.9f, 0.8f}, vectors.get(1), 1e-6f);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void embedBatchThrowsWhenHttpError() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            byte[] bytes = "upstream error".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            SparkEchoProperties props = new SparkEchoProperties();
            props.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            props.getEmbedding().setApiKey("test-key");

            OpenAiEmbeddingClient client = new OpenAiEmbeddingClient(props, new ObjectMapper());
            assertThrows(IllegalStateException.class, () -> client.embedBatch(List.of("a")));
        } finally {
            server.stop(0);
        }
    }
}
