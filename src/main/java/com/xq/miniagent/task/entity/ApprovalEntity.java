package com.xq.miniagent.task.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 单次工具审批。摘要和指纹用于复核，禁止持久化第二份文件或工具参数。 */
@Getter
@Setter
@TableName("agent_task_approval")
public class ApprovalEntity {
    /** 自增历史顺序，不对外公开。 */
    @TableId(type = IdType.AUTO)
    private Long requestNo;
    /** 公开审批编号。 */
    private String approvalId;
    /** 原任务编号。 */
    private String taskId;
    /** 原会话所有者。 */
    private String ownerId;
    /** 模型轮次，从 1 开始。 */
    private int roundNo;
    /** 待执行步骤编号。 */
    private int stepNo;
    /** 预计登记的尝试编号。 */
    private int attemptNo;
    /** 模型可见别名。 */
    private String toolName;
    /** 不含参数的操作摘要。 */
    private String summary;
    /** 身份、调用、执行位置和原文的 SHA-256 校验值。 */
    private String fingerprint;
    /** 当前审批状态，初始 WAITING。 */
    private String approvalStatus;
    /** 数据库申请时间。 */
    private LocalDateTime requestedAt;
    /** 首次保存时固定的截止时间。 */
    private LocalDateTime deadline;
    /** 所有者的决定，未决定时为空。 */
    private String decision;
    /** 处理人，自动到期时为空。 */
    private String decidedBy;
    /** 可选理由，取消和到期时保存原因。 */
    private String reason;
    /** 处理时间，待批时为空。 */
    private LocalDateTime decidedAt;
    /** 已批准内容发生变化的时间，可空。 */
    private LocalDateTime invalidatedAt;
    /** 复核失败原因，可空。 */
    private String invalidReason;
}
