package com.xq.miniagent.task;

import java.time.LocalDateTime;

/**
 * stepNo、attemptNo、roundNo、stepType 描述执行顺序，operationId 和 callId 标识工具调用，status 标识结果。
 * inputTokens、outputTokens 可为空，estimated 与 unconfirmedCost 区分估算和未知费用。
 * startedAt、finishedAt 是本次尝试起止时间，decision、resolvedAt 为可选的处理决定和时间。
 */
public record StepView(int stepNo, int attemptNo, int roundNo, String stepType, String operationId,
                       String callId, String status, Long inputTokens, Long outputTokens, Boolean estimated,
                       boolean unconfirmedCost, LocalDateTime startedAt, LocalDateTime finishedAt,
                       String decision, LocalDateTime resolvedAt) {
}
