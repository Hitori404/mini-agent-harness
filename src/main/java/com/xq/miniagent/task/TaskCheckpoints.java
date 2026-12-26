package com.xq.miniagent.task;

import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.RunState;

/** 将检查点接口绑定到当前任务 taskId，交给 journal 按步骤提交。 */
record TaskCheckpoints(String taskId, StepJournal journal) implements CheckpointStore {

    /** 返回任务最近一次提交的完整状态。 */
    public RunState Load() {
        return journal.Load(taskId);
    }

    /** 仅允许保存本任务的执行现场 state。 */
    public void Save(RunState state) {
        if (!taskId.equals(state.taskId())) {
            throw new TaskConflict("检查点任务编号不匹配。");
        }
        journal.Save(state);
    }
}
