package com.xq.miniagent.common.exception;

import org.springframework.http.HttpStatus;

/** 对外可披露的错误定义，内部错误编号与既有 HTTP 状态分开维护。 */
public interface ErrorCode {

    /** 返回跨模块唯一且稳定的错误编号。 */
    int getCode();

    /** 返回可以直接展示的中文说明，不包含请求、凭据或底层异常。 */
    String getMessage();

    /** 返回对应的 HTTP 状态。 */
    HttpStatus getHttpStatus();
}
