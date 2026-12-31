package com.xq.miniagent.task.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 所有者对指定申请作出的决定。
 * @param decision 仅允许批准或拒绝
 * @param reason 可选理由，最多 2048 个字符，不得包含凭据
 */
public record ApprovalDecisionDTO(@NotNull Decision decision, @Size(max = 2048) String reason) {

    /** 一次决定仅对本次尝试有效。 */
    public enum Decision {
        /** 恢复调度，登记前仍须复核。 */
        APPROVE,
        /** 取消整个任务。 */
        REJECT
    }
}
