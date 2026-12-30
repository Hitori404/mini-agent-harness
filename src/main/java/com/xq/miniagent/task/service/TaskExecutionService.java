package com.xq.miniagent.task.service;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.model.RejectedModelReply;
import com.xq.miniagent.task.TaskRecord;

import java.util.List;

/** 后台执行的短事务边界，领取、实际调用和结果提交相互独立。 */
public interface TaskExecutionService {

    /** 返回仍有有效归属的中断任务编号，供启动恢复使用。 */
    List<String> listInterrupted();

    /** 返回按到期时间排序的候选队首，不能将扫描结果直接当作执行许可。 */
    List<String> listDue();

    /** 核对归属、队首、状态和到期时间，竞争失败返回空，成功时返回已提交的运行中任务。 */
    TaskRecord claim(String taskId);

    /** 沙箱状态无法确认时延后核对同一任务，保留队首、检查点及已领取标志。 */
    void defer(TaskRecord task);

    /** 将最终回答、记忆、成功状态和队首交接一起提交。现场失配时抛出冲突并回滚。 */
    void complete(TaskRecord task, RunState state);

    /** 记录明确失败及可公开的固定原因，只在任务仍是运行中的队首时放行下一项。 */
    void fail(TaskRecord task, String kind, String reason);

    /** 拒收模型回复时仅结算用量和未确认费用，保留原现场并结束当前任务。 */
    void rejectModel(TaskRecord task, RejectedModelReply failure);
}
