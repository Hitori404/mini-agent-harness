package com.xq.miniagent.task.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 一次模型或工具调用尝试。请求、结果正文和核实理由不得进入公开步骤列表。 */
@Getter
@Setter
@TableName("agent_task_step")
public class TaskStepEntity {

    /** 数据库自增主键，插入前为空。 */
    @TableId(value = "step_id", type = IdType.AUTO)
    private Long stepId;

    /** 所属任务编号。 */
    private String taskId;

    /** 所在模型轮次，从 1 开始。 */
    private Integer roundNo;

    /** 调用类型，MODEL 或 TOOL。 */
    private String stepType;

    /** 任务内步骤编号，从 1 开始。 */
    private Integer stepNo;

    /** 该步骤内的尝试编号，从 1 开始。 */
    private Integer attemptNo;

    /** 同一工具步骤重试时保持的操作编号，模型调用时为空。 */
    private String operationId;

    /** 模型分配的工具调用编号，模型步骤时为空。 */
    private String callId;

    /** 尝试状态，登记时为 RUNNING。 */
    private String status;

    /** 调用前实际输入的 JSON。 */
    private String requestJson;

    /** 已确认的结果 JSON，无可存结果时为空。 */
    private String resultJson;

    /** 模型输入 Token 数，未知或非模型步骤时为空。 */
    private Long inputTokens;

    /** 模型输出 Token 数，未知或非模型步骤时为空。 */
    private Long outputTokens;

    /** 是否使用估算值，没有用量信息时可为空。 */
    private Boolean estimated;

    /** 本次尝试是否存在无法确认的费用。 */
    private Boolean unconfirmedCost;

    /** 数据库登记的开始时间，精确到微秒，也是中断恢复的退避起点。 */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime startedAt;

    /** 结束时间，执行中为空，精确到微秒。 */
    private LocalDateTime finishedAt;

    /** 管理员的处理决定，尚未核实时为空。 */
    private String decision;

    /** 管理员提交的核实依据，尚未核实时为空。 */
    private String resolutionReason;

    /** 核实时间，尚未核实时为空，精确到微秒。 */
    private LocalDateTime resolvedAt;
}
