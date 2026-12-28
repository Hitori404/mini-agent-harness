package com.xq.miniagent.tool;

/**
 * 传给工具的单次尝试上下文。
 *
 * @param taskId 所属任务编号
 * @param round 从 1 开始的模型轮次
 * @param toolCallId 模型在当前轮次分配的调用编号
 * @param operationId 同一步骤跨尝试不变的操作标识
 * @param attempt 从 1 开始的本步骤尝试次数
 */
public record ToolExecutionContext(String taskId, int round, String toolCallId, String operationId, int attempt) {
}
