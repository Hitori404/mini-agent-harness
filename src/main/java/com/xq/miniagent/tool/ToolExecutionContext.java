package com.xq.miniagent.tool;

/** taskId、round 和 toolCallId 定位本次调用。重试保留 operationId 并递增 attempt。 */
public record ToolExecutionContext(String taskId, int round, String toolCallId, String operationId, int attempt) {
}
