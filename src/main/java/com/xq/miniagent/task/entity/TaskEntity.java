package com.xq.miniagent.task.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 持久化任务。请求、现场和内部失败分类只在服务端读写，不直接序列化到响应。 */
@Getter
@Setter
@TableName("agent_task")
public class TaskEntity {

    /** 首次受理分配的任务编号，重试和恢复时保持不变。 */
    @TableId(value = "task_id", type = IdType.INPUT)
    private String taskId;

    /** 首次受理请求的追踪编号，用于关联最终问答。 */
    private String submissionTraceId;

    /** 所属会话编号。 */
    private String sessionId;

    /** 会话内唯一的受理序号，从 1 开始。 */
    private Long sequenceNo;

    /** 会话内的幂等键，同步调用未指定时为空。 */
    private String idempotencyKey;

    /** 经校验的原始请求 JSON，供判重和执行使用。 */
    private String requestJson;

    /** 当前任务状态，受理时为 PENDING。 */
    private String status;

    /** 最近提交的执行阶段，数据库初始值为 PREPARE。 */
    private String phase;

    /** 是否已被领取过，等待重试时仍为真。 */
    private Boolean started;

    /** 最新可恢复现场，尚未登记尝试时为空。 */
    private String checkpointJson;

    /** 成功结果或拒收模型回复后的已知用量，未产生时为空。 */
    private String resultJson;

    /** 是否存在可能计费但无法核实的模型调用。 */
    private Boolean unconfirmedCost;

    /** 已安排的累计重试次数，不含首次执行。 */
    private Integer retryCount;

    /** 可再次领取的数据库时间，精确到微秒。 */
    private LocalDateTime nextRetryAt;

    /** 成功写入的问答编号，其他状态下为空。 */
    private Long turnId;

    /** 可对调用者公开的错误摘要，正常时为空。 */
    private String errorMessage;

    /** 内部失败分类，未失败时为空。 */
    private String failureKind;

    /** 由数据库生成的受理时间，精确到微秒。 */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime createdAt;

    /** 由数据库维护的最后变更时间，精确到微秒。 */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime updatedAt;
}
