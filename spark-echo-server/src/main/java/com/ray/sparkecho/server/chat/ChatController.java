package com.ray.sparkecho.server.chat;

import com.ray.sparkecho.server.chat.dto.ChatStreamRequest;
import com.ray.sparkecho.server.chat.entity.ChatMessage;
import com.ray.sparkecho.server.chat.entity.ChatSession;
import com.ray.sparkecho.server.common.ApiResponse;
import com.ray.sparkecho.server.common.BizException;
import com.ray.sparkecho.server.common.UserContext;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * 前台划词伴学接口：结构化 SSE 流式提问 + 历史会话/消息查询。
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@Valid @RequestBody ChatStreamRequest request) {
        return chatService.streamChat(UserContext.getUserId(), request);
    }

    @GetMapping("/sessions")
    public ApiResponse<List<ChatSession>> listSessions(
            @RequestParam(required = false) Short reviewStatus,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ApiResponse.ok(chatService.listSessions(UserContext.getUserId(), reviewStatus, page, size));
    }

    @GetMapping("/sessions/{id}/messages")
    public ApiResponse<List<ChatMessage>> listMessages(@PathVariable("id") Long sessionId) {
        return ApiResponse.ok(chatService.listMessages(UserContext.getUserId(), sessionId));
    }

    @DeleteMapping("/sessions/{id}")
    public ApiResponse<Map<String, Object>> deleteSession(@PathVariable("id") Long sessionId) {
        chatService.deleteSession(UserContext.getUserId(), sessionId);
        return ApiResponse.ok(Map.of("deletedId", sessionId));
    }

    @DeleteMapping("/sessions")
    public ApiResponse<Map<String, Object>> deleteSessions(
            @RequestParam(defaultValue = "processed") String scope
    ) {
        if (!"processed".equalsIgnoreCase(scope)) {
            throw new BizException("INVALID_SCOPE", "仅支持 scope=processed（清理已沉淀/已忽略会话）");
        }
        int count = chatService.deleteProcessedSessions(UserContext.getUserId());
        return ApiResponse.ok(Map.of("deletedCount", count));
    }
}
