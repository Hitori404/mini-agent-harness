package com.xq.miniagent.task.mapper;

/**
 * 管理员核实当前尝试后写入任务的下一位置。
 *
 * @param taskId 待核实的任务编号
 * @param status 终止时为 FAILED，否则为 PENDING
 * @param phase 核实后应保留或恢复的执行阶段
 * @param checkpointJson 新的检查点，终止时为空并保留旧现场
 * @param errorMessage 仅终止时提供的公开说明
 * @param failureKind 仅终止时提供的内部失败分类
 */
public record TaskResolutionUpdate(String taskId, String status, String phase, String checkpointJson,
                                   String errorMessage, String failureKind) {
}
