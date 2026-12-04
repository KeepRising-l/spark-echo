package com.ray.sparkecho.server.rag;

import java.util.ArrayList;
import java.util.List;

/**
 * 文本向量化客户端抽象（方便业务对接 OpenAI 兼容 /embeddings 接口，也方便单测 Mock）。
 */
public interface EmbeddingClient {

    /**
     * 当前是否已配置可用的 Embedding API Key。
     */
    boolean isConfigured();

    /**
     * 将单条输入文本转为浮点向量。
     */
    float[] embed(String text);

    /**
     * 批量向量化多条切片文本（一次 HTTP 往返降低网络开销）；默认实现回退到逐条 embed。
     */
    default List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> result = new ArrayList<>(texts.size());
        for (String text : texts) {
            result.add(embed(text));
        }
        return result;
    }
}
