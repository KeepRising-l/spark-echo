package com.ray.sparkecho.server.common;

/**
 * 当前请求用户上下文（ThreadLocal）。
 * MVP 阶段由 UserContextInterceptor 解析 X-User-Id 写入，后续升级 JWT 仅需替换拦截器。
 */
public final class UserContext {

    private static final ThreadLocal<Long> CURRENT_USER_ID = new ThreadLocal<>();

    private UserContext() {
    }

    public static void setUserId(Long userId) {
        CURRENT_USER_ID.set(userId);
    }

    public static Long getUserId() {
        Long userId = CURRENT_USER_ID.get();
        if (userId == null) {
            throw new BizException("UNAUTHORIZED", "缺少当前用户上下文");
        }
        return userId;
    }

    public static void clear() {
        CURRENT_USER_ID.remove();
    }
}
