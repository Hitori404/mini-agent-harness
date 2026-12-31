package com.xq.miniagent.task.enums;

import com.xq.miniagent.common.exception.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/** 任务错误使用 20 开头的编号。对外沿用既有的状态码和说明。 */
@Getter
@RequiredArgsConstructor
public enum TaskErrorCode implements ErrorCode {
    /** 缺少任务或调用者无权访问，不能据此推断其他会话的数据。 */
    NOT_FOUND(20001, "任务不存在。", HttpStatus.NOT_FOUND),
    /** 同一幂等键对应不同的输入。 */
    KEY_CONFLICT(20002, "幂等键已用于不同请求。"),
    /** 已经启动、取消或结束，不能再按未执行任务取消。 */
    NOT_CANCELLABLE(20003, "只能取消首次执行前的排队任务。"),
    /** 锁定队列后发现任务不再是队首。 */
    NOT_HEAD(20004, "任务已离开队首。"),
    /** 不满足提交最终问答的条件。 */
    NOT_COMPLETABLE(20005, "无法提交当前任务。"),
    /** 结束状态已由其他操作写入。 */
    ALREADY_FINISHED(20006, "任务已结束。"),
    /** 检查点与当前任务不匹配。 */
    CHECKPOINT_MISMATCH(20007, "检查点任务编号不匹配。"),
    /** 开始尝试时发现位置与上个检查点不连续。 */
    POSITION_CHANGED(20008, "任务执行位置已改变。"),
    /** 缺少对应的步骤开始记录。 */
    STEP_NOT_STARTED(20009, "当前步骤未登记。"),
    /** 检查点写入时任务已不再运行。 */
    NOT_RUNNING(20010, "任务不在执行中。"),
    /** 结果只能写入仍在运行的步骤尝试。 */
    STEP_ENDED(20011, "当前步骤尝试已结束。"),
    /** 同一模型尝试不能重复结算。 */
    MODEL_ATTEMPT_ENDED(20012, "当前模型尝试已结束。"),
    /** 同一尝试不能重复安排退避。 */
    ATTEMPT_ENDED(20013, "该次尝试已结束。"),
    /** 工具尝试已离开待处理状态。 */
    TOOL_ATTEMPT_HANDLED(20014, "该次工具尝试已处理。"),
    /** 当前队首未等待人工处理。 */
    NO_RESOLUTION_REQUIRED(20015, "当前任务无需人工核实。"),
    /** 请求中的操作编号或尝试编号已过期。 */
    STALE_RESOLUTION(20016, "待核实的操作或尝试已改变。"),
    /** 并发核实只有首个成功提交的决定生效。 */
    ALREADY_RESOLVED(20017, "该操作已核实。"),
    /** 仅允许处理当前未过期、未作决定的申请。 */
    STALE_APPROVAL(20018, "审批已处理、失效或到期。");

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;

    TaskErrorCode(int code, String message) {
        this(code, message, HttpStatus.CONFLICT);
    }
}
