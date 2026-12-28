package com.xq.miniagent.task;

/**
 * 区分首次等待中出现的失败与重复提交后读到的历史失败。
 * @param task 调用方当前可见的任务状态
 * @param failedDuringWait 是否在本次同步等待期间首次观察到任务失败
 */
public record TaskSubmission(TaskRecord task, boolean failedDuringWait) {
}
