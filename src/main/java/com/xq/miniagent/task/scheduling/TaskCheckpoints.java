package com.xq.miniagent.task.scheduling;

import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.service.StepJournalService;

/** 将任务编号绑定到执行器的检查点接口，拒绝跨任务写入。 */
record TaskCheckpoints(String taskId, StepJournalService journal) implements CheckpointStore {

    /** 返回本任务最新的已提交现场，首次执行时为空。 */
    @Override
    public RunState Load() {
        return journal.load(taskId);
    }

    /** 校验任务编号并独立提交尝试和现场，位置冲突时抛出业务异常。 */
    @Override
    public void Save(RunState state) {
        if (!taskId.equals(state.taskId())) {
            throw new BusinessException(TaskErrorCode.CHECKPOINT_MISMATCH);
        }
        journal.save(state);
    }
}
