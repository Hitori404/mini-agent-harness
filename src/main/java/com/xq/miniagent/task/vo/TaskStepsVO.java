package com.xq.miniagent.task.vo;

import com.xq.miniagent.task.StepView;

import java.util.List;

/**
 * 已通过归属校验的任务尝试列表。
 * @param traceId 当前查询的追踪编号
 * @param taskId 任务标识
 * @param steps 按步骤和尝试编号升序排列的公开信息
 */
public record TaskStepsVO(String traceId, String taskId, List<StepView> steps) {
}
