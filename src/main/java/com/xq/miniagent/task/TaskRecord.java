package com.xq.miniagent.task;

/** 任务查询数据。taskId 稳定，sequenceNo 是本会话受理序号，resultJson 只在成功后存在。 */
public record TaskRecord(String taskId, String submissionTraceId, String sessionId, long sequenceNo, String status, String phase,
                         String requestJson, String resultJson, String errorMessage, String failureKind,
                         boolean unconfirmedCost, int retryCount, java.time.LocalDateTime nextRetryAt) {

    /** 判断是否已结束，结果待核实的任务仍占用队首。 */
    public boolean Terminal() {
        return "SUCCEEDED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
    }
}
