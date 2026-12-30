package com.xq.miniagent.sandbox.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.xq.miniagent.tool.ToolExecutionContext;
import lombok.Getter;
import lombok.Setter;

/** 会话的唯一绑定。创建标识在远端调用前提交，回收后由数据库解除唯一约束。 */
@Getter
@Setter
@TableName("agent_session_sandbox")
public class SandboxBinding {
    /** 区分大小写的会话标识。 */
    @TableId(type = IdType.INPUT)
    private String sessionId;
    /** 实例创建时的会话归属，不随归属修改而转让实例。 */
    private String ownerId;
    /** 不含用户数据的随机创建标识，响应丢失时据此找回实例。 */
    private String ticket;
    /** 远端编号，创建未确认时为空。 */
    private String sandboxId;
    /** 当前生命周期状态。 */
    private State state;
    /** 已确认写入文件的任务，尚未写入时为空。 */
    private String writeTask;
    /** 最近已确认持久化的操作编号，跨重试保持不变。 */
    private String writeOperation;
    /** 最近已确认持久化的尝试编号，从 1 开始。 */
    private Integer writeAttempt;

    /** 仅任务、操作和尝试三者完全相符时，才可用已提交的回执确认这次替换。 */
    public boolean hasReceipt(ToolExecutionContext attempt) {
        return attempt.taskId().equals(writeTask) && attempt.operationId().equals(writeOperation)
                && Integer.valueOf(attempt.attempt()).equals(writeAttempt);
    }

    /** 状态跨进程重启保留，不能仅凭本地超时释放绑定。 */
    public enum State {
        /** 已提交创建意图，只允许按创建标识查询。 */
        CREATING,
        /** 可重新核实并分配给该会话。 */
        READY,
        /** 已开始使用，交接前必须验证清理。 */
        LEASED,
        /** 禁止复用，待远端确认停用。 */
        RETIRING
    }
}
