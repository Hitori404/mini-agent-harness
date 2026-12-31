package com.xq.miniagent.task.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;

/**
 * 审批历史与单项详情。approvalId 唯一标识申请，roundNo、stepNo、attemptNo 定位预计执行的尝试。
 * toolName 和 summary 为公开操作摘要，status 为当前审批状态，requestedAt、deadline 为申请和截止时间。
 * decision、decidedBy、reason、decidedAt 记录决定或取消、超时处理，失效后另记 invalidatedAt 和 invalidReason。
 * 仅查看尚有效的待批详情时才有 preview，时间使用数据库本地时间。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApprovalVO(String approvalId, int roundNo, int stepNo, int attemptNo, String toolName,
                         String summary, String status, LocalDateTime requestedAt, LocalDateTime deadline,
                         String decision, String decidedBy, String reason, LocalDateTime decidedAt,
                         LocalDateTime invalidatedAt, String invalidReason, ApprovalPreviewVO preview) {
}
