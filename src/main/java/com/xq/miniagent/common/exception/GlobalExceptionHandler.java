package com.xq.miniagent.common.exception;

import com.xq.miniagent.common.logging.TraceContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Date;

/** 统一任务接口的错误边界。保留既有 HTTP 状态与错误 JSON，不向调用者公开数据库、凭据和堆栈。 */
@Slf4j
@RestControllerAdvice(basePackages = "com.xq.miniagent.task.controller")
public class GlobalExceptionHandler {

    /** 只使用已定义的公开错误码，不拼接触发错误的用户输入。 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<RequestError> handleBusiness(BusinessException failure) {
        return requestError(failure.getErrorCode());
    }

    /** 请求体、分页或执行器参数格式错误统一返回 400，请求编号在参数解析之前已生成。 */
    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, MethodArgumentNotValidException.class})
    public ResponseEntity<RequestError> handleInvalidRequest() {
        return requestError(CommonErrorCode.INVALID_ARGUMENT);
    }

    /** 个人与管理入口的身份验证失败使用相同说明。 */
    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<RequestError> handleUnauthorized() {
        return requestError(CommonErrorCode.INVALID_CREDENTIAL);
    }

    /** 未预期故障沿用原 500 结构，日志只记录可用于定位的请求编号、错误码和异常类型。 */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ServerError> handleUnexpected(RuntimeException failure, HttpServletRequest request) {
        CommonErrorCode error = CommonErrorCode.INTERNAL_ERROR;
        log.error("任务请求处理失败 code={} type={}", error.getCode(), failure.getClass().getSimpleName());
        HttpStatus status = error.getHttpStatus();
        ServerError body = new ServerError(new Date(), status.value(), status.getReasonPhrase(),
                request.getRequestURI());
        return ResponseEntity.status(status).body(body);
    }

    private ResponseEntity<RequestError> requestError(ErrorCode error) {
        return ResponseEntity.status(error.getHttpStatus()).body(new RequestError(TraceContext.traceId(),
                error.getMessage()));
    }

    /** 已知错误只公开本次请求编号 traceId 和安全说明 error。 */
    public record RequestError(String traceId, String error) {
    }

    /** 兼容旧版默认错误页的时间、状态码、标准原因和请求路径，不回显查询参数。 */
    public record ServerError(Date timestamp, int status, String error, String path) {
    }
}
