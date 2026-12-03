package com.ray.sparkecho.server.chat.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 前台划词伴学流式提问请求体（POST /api/chat/stream）。
 */
public record ChatStreamRequest(
        Long sessionId,                         // 首次提问传 null；同一会话继续追问时传首包 meta 返回的 sessionId
        String selectedText,                    // 可选：用户划选的原文片段（自由对话、闲聊或追问时可不传）
        String sourceUrl,                       // 可选：来源网页/文档 URL（供 fetch_url 补全上下文）
        @NotBlank(message = "question 不能为空")
        String question                         // 用户的具体提问（唯一必填项）
) {
}
