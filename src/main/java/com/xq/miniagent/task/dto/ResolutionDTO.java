package com.xq.miniagent.task.dto;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;

/**
 * 绑定一次明确的人工核实，必须在确认管理权限和待处理状态后再校验决定。
 * @param operationId 原工具操作编号，跨重试不变
 * @param attemptNo 当前尝试编号，从 1 开始
 * @param decision 核实决定
 * @param reason 非空白核实理由，至多 2048 个字符
 * @param result 仅补录时必填，可以是空字符串
 * @param notExecuted 是否确认原操作未执行
 * @param executionStopped 是否确认原执行已停止
 * @param safeToRetry 是否确认重试安全
 */
public record ResolutionDTO(String operationId, Integer attemptNo, Decision decision, String reason, String result,
                            Boolean notExecuted, Boolean executionStopped, Boolean safeToRetry) {

    /** 核实决定使用原有 HTTP 和持久化协议的名称。 */
    public enum Decision {
        /** 补录已在外部执行的工具结果。 */
        CONFIRM,
        /** 批准重新尝试同一操作。 */
        RETRY,
        /** 终止当前任务并放行下一项。 */
        TERMINATE
    }

    /** 校验操作和决定，三项安全声明均为真时才允许批准重试，否则抛出参数错误。 */
    public void validate() {
        if (operationId == null || operationId.isBlank() || attemptNo == null || attemptNo < 1
                || decision == null || reason == null || reason.isBlank() || reason.length() > 2048) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        if (decision == Decision.CONFIRM && result == null) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        if (decision == Decision.RETRY && !(Boolean.TRUE.equals(notExecuted)
                && Boolean.TRUE.equals(executionStopped) && Boolean.TRUE.equals(safeToRetry))) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
    }
}
