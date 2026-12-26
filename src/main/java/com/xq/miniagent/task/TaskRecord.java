package com.xq.miniagent.task;

/**
 * taskId 关联首次请求 submissionTraceId，sessionId 和 sequenceNo 确定排队位置，status 和 phase 描述进度。
 * requestJson 保存请求，resultJson 保存结果或已知用量，errorMessage 与 failureKind 记录失败信息。
 * unconfirmedCost 标记未知费用，retryCount 与 nextRetryAt 表示累计重试和下次调度时间。
 */
public record TaskRecord(String taskId, String submissionTraceId, String sessionId, long sequenceNo, String status, String phase,
                         String requestJson, String resultJson, String errorMessage, String failureKind,
                         boolean unconfirmedCost, int retryCount, java.time.LocalDateTime nextRetryAt) {

    /** 判断是否已结束，结果待核实的任务仍占用队首。 */
    public boolean Terminal() {
        return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }
}
