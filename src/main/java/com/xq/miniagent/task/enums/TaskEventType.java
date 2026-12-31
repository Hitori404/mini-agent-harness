package com.xq.miniagent.task.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 进度事件的完整公开词表。不能使用模型、工具返回值或异常原文作摘要。 */
@Getter
@RequiredArgsConstructor
public enum TaskEventType {
    /** 首次受理。 */
    TASK_ACCEPTED("任务已入队"),
    /** 首次领取。 */
    TASK_STARTED("任务开始执行"),
    /** 本次请求已登记。 */
    MODEL_STARTED("开始请求模型"),
    /** 回复用量已记账。 */
    MODEL_COMPLETED("模型已回复"),
    /** 尝试尚未开始。 */
    APPROVAL_REQUIRED("等待会话所有者审批"),
    /** 批准或拒绝。 */
    APPROVAL_DECIDED("审批决定已保存"),
    /** 工具尝试已提交。 */
    TOOL_STARTED("开始调用工具"),
    /** 已保存明确成功的结果。 */
    TOOL_COMPLETED("工具调用成功"),
    /** 已保存明确失败的结果。 */
    TOOL_FAILED("工具调用失败"),
    /** 已持久化退避时间。 */
    RETRY_SCHEDULED("已安排重试"),
    /** 等待管理员核实。 */
    RESOLUTION_REQUIRED("工具结果待核实"),
    /** 已应用管理员决定。 */
    RESOLUTION_COMPLETED("核实决定已保存"),
    /** 问答和记忆已提交。 */
    TASK_SUCCEEDED("任务已完成"),
    /** 失败并交接队首。 */
    TASK_FAILED("任务失败"),
    /** 已取消。 */
    TASK_CANCELLED("任务已取消");

    private final String message;
}
