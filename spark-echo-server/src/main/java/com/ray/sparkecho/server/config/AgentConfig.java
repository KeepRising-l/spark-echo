package com.ray.sparkecho.server.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ray.sparkecho.agent.core.AgentLoop;
import com.ray.sparkecho.agent.llm.LlmClient;
import com.ray.sparkecho.agent.llm.LlmConfig;
import com.ray.sparkecho.agent.llm.OpenAiLlmClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 将纯 Java 的 spark-echo-agent 内核装配为 Spring Bean，并初始化 SSE 异步线程池。
 */
@Configuration
public class AgentConfig {

    @Bean
    public LlmClient llmClient(SparkEchoProperties props, ObjectMapper objectMapper) {
        SparkEchoProperties.Llm llm = props.getLlm();
        Duration timeout = Duration.ofSeconds(Math.max(10, llm.getTimeoutSeconds()));
        LlmConfig config = new LlmConfig(llm.getBaseUrl(), llm.getApiKey(), llm.getModel(), timeout, 3, 500L);
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        return new OpenAiLlmClient(config, httpClient, objectMapper);
    }

    @Bean
    public AgentLoop agentLoop(LlmClient llmClient, ObjectMapper objectMapper) {
        return new AgentLoop(llmClient, objectMapper);
    }

    // 独立 SSE 与并行盲区召回线程池，避免阻塞 Tomcat 工作线程
    @Bean(name = "chatSseExecutor", destroyMethod = "shutdown")
    public ExecutorService chatSseExecutor() {
        return Executors.newFixedThreadPool(12, r -> {
            Thread t = new Thread(r);
            t.setName("sparkecho-sse-" + t.getId());
            t.setDaemon(true);
            return t;
        });
    }
}
