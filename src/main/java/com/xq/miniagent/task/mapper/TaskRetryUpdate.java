package com.xq.miniagent.task.mapper;

import java.time.LocalDateTime;

/**
 * 关闭一次尝试后写入任务的退避或失败信息。
 *
 * @param taskId 正在执行的任务编号
 * @param status 继续等待时为 PENDING，用尽次数时为 FAILED
 * @param markUnconfirmed 本次尝试是否要求将检查点中的费用标记置为真
 * @param unconfirmedCost 历次尝试累计的费用不确定标记
 * @param retryIncrement 新安排一次重试时为 1，耗尽时为 0
 * @param delayMicros 从起点算起的等待微秒数
 * @param interruptedAt 恢复中断时使用原尝试开始时间，正常失败传空值并以数据库当前时间为准
 * @param errorMessage 仅重试已耗尽时提供的公开说明
 * @param failureKind 仅重试已耗尽时提供的内部失败分类
 */
public record TaskRetryUpdate(String taskId, String status, boolean markUnconfirmed, boolean unconfirmedCost,
                              int retryIncrement, long delayMicros, LocalDateTime interruptedAt,
                              String errorMessage, String failureKind) {
}
