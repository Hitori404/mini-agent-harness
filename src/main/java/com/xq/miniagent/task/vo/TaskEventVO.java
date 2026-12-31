package com.xq.miniagent.task.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.xq.miniagent.task.enums.TaskEventType;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;

/**
 * SSE 的数据白名单。taskId 和 eventId 唯一标识事件，eventType、timestamp、status 和 message 固定在提交时。
 * roundNo、stepNo、attemptNo 标记本次调用位置，未登记时省略尝试号。toolName 和 approvalId 按需提供。
 * durationMs 以毫秒为单位，usage 只在模型结果、重试计费提示和任务终态出现。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TaskEventVO(String taskId, long eventId, TaskEventType eventType, LocalDateTime timestamp,
                          String status, String message, Integer roundNo, Integer stepNo, Integer attemptNo,
                          String toolName, String approvalId, Long durationMs, Usage usage) {

    /**
     * inputTokens、outputTokens 未知时为空，cost 缺少单价时为空。
     * estimated 表示包含估算，unconfirmedCost 表示可能另有费用。
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Usage(BigInteger inputTokens, BigInteger outputTokens, BigDecimal cost, boolean estimated,
                        boolean unconfirmedCost) {
    }
}
