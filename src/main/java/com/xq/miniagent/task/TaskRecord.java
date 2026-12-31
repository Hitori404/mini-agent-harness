package com.xq.miniagent.task;

import java.time.LocalDateTime;

/**
 * taskId 关联首次请求 submissionTraceId，sessionId 和 sequenceNo 确定排队位置，status 和 phase 描述进度。
 * requestJson 保存请求，resultJson 保存结果或已知用量，errorMessage 与 failureKind 记录失败信息。
 * unconfirmedCost 标记未知费用，retryCount 与 nextRetryAt 表示累计重试和下次调度时间。
 * stopRequested 仅主动停止时为真，partialReply 仅保留已检查的部分正文。
 * submittedBy 和 approvalEnabled 固定受理身份与策略，approvalId 和 approvalDeadline 仅在等待时存在。
 */
public record TaskRecord(String taskId, String submissionTraceId, String sessionId, long sequenceNo,
                         String status, String phase,
                         String requestJson, String resultJson, String errorMessage, String failureKind,
                         boolean unconfirmedCost, int retryCount, LocalDateTime nextRetryAt,
                         String submittedBy, boolean approvalEnabled, String approvalId, LocalDateTime approvalDeadline,
                         Boolean stopRequested, String partialReply) {

    /** 兼容没有审批策略和事件历史的旧任务。 */
    public TaskRecord(String taskId, String submissionTraceId, String sessionId, long sequenceNo,
                      String status, String phase, String requestJson, String resultJson, String errorMessage,
                      String failureKind, boolean unconfirmedCost, int retryCount, LocalDateTime nextRetryAt) {
        this(taskId, submissionTraceId, sessionId, sequenceNo, status, phase, requestJson, resultJson, errorMessage,
                failureKind, unconfirmedCost, retryCount, nextRetryAt, null, false, null, null, null, null);
    }

    /** 判断是否已结束，结果待核实的任务仍占用队首。 */
    public boolean isTerminal() {
        return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }

    /** 已结束或需要人工核实时同步调用无需再等待，后者仍然占用队首。 */
    public boolean canStopWaiting() {
        return isTerminal() || "UNKNOWN".equals(status) || "WAITING_APPROVAL".equals(status);
    }
}
