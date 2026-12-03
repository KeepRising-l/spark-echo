package com.ray.sparkecho.server.common;

/**
 * 业务异常基类，携带明确错误码供接口与 SSE error 事件统一返回。
 */
public class BizException extends RuntimeException {

    private final String code;

    public BizException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
