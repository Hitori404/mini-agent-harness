package com.xq.miniagent.common.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/** 请求解析、凭据校验和未知错误使用 10 开头的公共错误编号。 */
@Getter
@RequiredArgsConstructor
public enum CommonErrorCode implements ErrorCode {
    /** 参数绑定或业务参数校验失败。 */
    INVALID_ARGUMENT(10001, "请求参数无效。", HttpStatus.BAD_REQUEST),
    /** 未提供有效的个人或管理凭据。 */
    INVALID_CREDENTIAL(10002, "调用凭据无效。", HttpStatus.UNAUTHORIZED),
    /** 无法安全向调用者解释的内部错误。 */
    INTERNAL_ERROR(10003, "服务内部错误。", HttpStatus.INTERNAL_SERVER_ERROR);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;
}
