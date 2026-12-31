package com.xq.miniagent.workbench.controller;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.common.exception.ErrorCode;
import com.xq.miniagent.tool.ToolFailure;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 新接口使用统一错误结构，已有任务控制器保留原协议。校验异常可能包含密钥，禁止输出原文。 */
@RestControllerAdvice(basePackageClasses = WorkbenchController.class)
@Slf4j
public class WorkbenchExceptionHandler {
    /** 仅公开预定义业务信息和状态码。 */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> business(BusinessException failure) {
        return error(failure.getErrorCode());
    }

    /** 拒绝未配置或无效的凭据。 */
    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Result<Void>> unauthorized() {
        return error(CommonErrorCode.INVALID_CREDENTIAL);
    }

    /** 绑定和格式错误不返回字段值。 */
    @ExceptionHandler({IllegalArgumentException.class, ToolFailure.class, MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<Result<Void>> invalid() {
        return error(CommonErrorCode.INVALID_ARGUMENT);
    }

    /** 未知错误仅记录类型和当前追踪上下文。 */
    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<Result<Void>> unexpected(RuntimeException failure) {
        log.error("工作台操作失败 type={}", failure.getClass().getSimpleName());
        return error(CommonErrorCode.INTERNAL_ERROR);
    }

    private ResponseEntity<Result<Void>> error(ErrorCode code) {
        return ResponseEntity.status(code.getHttpStatus()).body(new Result<>(code.getCode(), code.getMessage(), null));
    }
}
