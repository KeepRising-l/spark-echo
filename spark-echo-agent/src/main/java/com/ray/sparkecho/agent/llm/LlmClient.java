package com.ray.sparkecho.agent.llm;

import com.ray.sparkecho.agent.model.AgentMessage;
import com.ray.sparkecho.agent.model.LlmResponse;
import com.ray.sparkecho.agent.tool.AgentTool;

import java.util.List;
import java.util.function.Consumer;

/**
 * 大模型流式调用抽象（方便业务接 OpenAI 兼容协议，也方便 AgentLoop 单测直接 Mock）。
 */
@FunctionalInterface
public interface LlmClient {

    // 流式对话接口，onTextDelta 在每收到文本分片时实时触发
    LlmResponse chatStream(
            List<AgentMessage> messages,
            List<AgentTool> tools,
            Consumer<String> onTextDelta
    );
}
