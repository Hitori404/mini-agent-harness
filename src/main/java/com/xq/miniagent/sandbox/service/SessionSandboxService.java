package com.xq.miniagent.sandbox.service;

import com.xq.miniagent.sandbox.SandboxLease;
import com.xq.miniagent.task.TaskRecord;

/** 调度器领取队首后才能为本次执行准备沙箱。 */
public interface SessionSandboxService {
    /** 核对实例、归属和队首，返回须在任务结束时关闭的连接。无法确认隔离时抛出沙箱故障。 */
    SandboxLease open(TaskRecord task);

    /** 根据队列状态续期或回收。仅用于单应用实例的定时维护。 */
    void maintain();
}
