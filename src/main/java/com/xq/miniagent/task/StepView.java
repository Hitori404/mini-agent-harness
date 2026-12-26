package com.xq.miniagent.task;

import java.time.LocalDateTime;

/** 对外展示步骤编号、尝试、用量和时点，保留未知用量为空，不输出原始请求及工具参数。 */
public record StepView(int stepNo, int attemptNo, int roundNo, String stepType, String operationId,
                       String callId, String status, Long inputTokens, Long outputTokens, Boolean estimated,
                       boolean unconfirmedCost, LocalDateTime startedAt, LocalDateTime finishedAt,
                       String decision, LocalDateTime resolvedAt) {
}
