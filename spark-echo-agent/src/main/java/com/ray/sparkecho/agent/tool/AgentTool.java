package com.ray.sparkecho.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * 业务工具统一接口。
 * 同一套 AgentLoop 通过挂载不同场景的 AgentTool 实现读写权限隔离。
 */
public interface AgentTool {

    /**
     * 工具唯一名称（供 OpenAI function calling 使用，如 search_cards）。
     */
    String name();

    /**
     * 给大模型看的工具功能与触发时机说明。
     */
    String description();

    /**
     * 工具入参的 JSON Schema（符合 OpenAI function.parameters 规范）。
     */
    Map<String, Object> parametersSchema();

    /**
     * 执行具体业务逻辑并返回给模型阅读的文本/JSON 结果；抛出异常时由 AgentLoop 捕获并作为 isError=true 回灌。
     */
    String execute(JsonNode arguments) throws Exception;
}
