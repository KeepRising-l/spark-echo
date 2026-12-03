package com.ray.sparkecho.server.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * MVP 极简用户上下文拦截器：读取 Header X-User-Id，未传时回落至默认演示用户（id=1）。
 */
@Component
public class UserContextInterceptor implements HandlerInterceptor {

    public static final String HEADER_USER_ID = "X-User-Id";

    private final long defaultUserId;

    public UserContextInterceptor(@Value("${sparkecho.auth.default-user-id:1}") long defaultUserId) {
        this.defaultUserId = defaultUserId;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String raw = request.getHeader(HEADER_USER_ID);
        long userId = defaultUserId;
        if (raw != null && !raw.isBlank()) {
            try {
                userId = Long.parseLong(raw.trim());
                if (userId <= 0) {
                    throw new BizException("INVALID_USER_ID", "X-User-Id 必须为正整数");
                }
            } catch (NumberFormatException ex) {
                throw new BizException("INVALID_USER_ID", "X-User-Id 格式非法");
            }
        }
        UserContext.setUserId(userId);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }
}
