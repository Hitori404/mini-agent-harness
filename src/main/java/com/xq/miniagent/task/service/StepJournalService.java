package com.xq.miniagent.task.service;

import com.xq.miniagent.agent.RunState;

/** 任务尝试和最近一次执行现场的持久化边界。 */
public interface StepJournalService {

    /** 读取最近提交的现场，尚未登记首次尝试时返回空。 */
    RunState load(String taskId);

    /**
     * 核对步骤及尝试编号，在一个事务内保存尝试和检查点。
     * 位置冲突时拒绝写入，模型回复无法保存时通过 RejectedModelReply 保留本次用量。
     */
    void save(RunState state);
}
