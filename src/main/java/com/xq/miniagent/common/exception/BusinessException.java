package com.xq.miniagent.common.exception;

import lombok.Getter;

/** 携带可公开错误码的业务异常。事务遇到该异常应当回滚。 */
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    /** 按已定义的错误码报告业务失败。 */
    public BusinessException(ErrorCode errorCode) {
        this(errorCode, null);
    }

    /** 包装底层异常供内部诊断，对外仅使用错误码中预定义的说明。 */
    public BusinessException(ErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
