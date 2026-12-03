package com.ray.sparkecho.server.rag;

/**
 * 文本向量化客户端抽象（方便业务对接 OpenAI 兼容 /embeddings 接口，也方便单测 Mock）。
 */
public interface EmbeddingClient {

    /**
     * 当前是否已配置可用的 Embedding API Key。
     */
    boolean isConfigured();

    /**
     * 将输入文本转为浮点向量。
     */
    float[] embed(String text);
}
