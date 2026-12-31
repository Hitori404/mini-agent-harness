package com.xq.miniagent.task.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.LocalDateTime;

/**
 * 单项任务的公开状态。省略不适用的字段，结果沿用历史协议平铺在同一级。
 * @param taskId 稳定的任务标识
 * @param sessionId 所属会话
 * @param traceId 当前查询或受理请求编号
 * @param sequenceNo 会话内从 1 开始的受理序号
 * @param status 当前任务状态
 * @param phase 最新执行阶段
 * @param unconfirmedCost 是否有尚未确定的额外费用
 * @param retryCount 已安排的累计重试次数
 * @param nextRetryAt 仅待重试时存在，使用数据库本地时间
 * @param error 可公开的失败或待核实原因，没有时省略
 * @param approvalId 当前待批编号，非待批状态省略
 * @param approvalDeadline 该申请的数据库本地截止时间，非待批状态省略
 * @param stopRequested 主动停止时为真，其余省略
 * @param partialReply 已停止任务的安全正文，不作为成功回答
 * @param result 已有的回答或用量，没有时省略
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TaskVO(String taskId, String sessionId, String traceId, long sequenceNo, String status,
                     String phase, boolean unconfirmedCost, int retryCount, String nextRetryAt, String error,
                     String approvalId, LocalDateTime approvalDeadline, Boolean stopRequested, String partialReply,
                     @JsonUnwrapped TaskResultVO result) {
}
