package com.xq.miniagent.task.scheduling;

import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.AnswerHub;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.service.ApprovalService;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.tool.ToolRegistry;

/** 将任务编号绑定到执行器的检查点接口，拒绝跨任务写入。 */
record TaskCheckpoints(TaskRecord task, StepJournalService journal, ApprovalService approvals,
                       AnswerHub previews) implements CheckpointStore {

    /** {@inheritDoc} HTTP 入口采用任务所属的回复通道。 */
    @Override
    public ModelReply chat(RunState state, ChatModel model) {
        return previews.call(state, model);
    }

    /** 仅用于在已提交暂停状态后退出资源作用域，不携带执行现场。 */
    static final class Paused extends RuntimeException {
    }

    /** 仅 HTTP 任务按固定策略处理。未放行时退出调用循环，不保存 started 现场。 */
    @Override
    public void beginTool(RunState state, ToolRegistry tools) {
        if (!task.approvalEnabled()) {
            Save(state);
        } else if (!approvals.beginTool(task, state, tools)) {
            throw new Paused();
        }
    }

    /** 返回本任务最新的已提交现场，首次执行时为空。 */
    @Override
    public RunState Load() {
        return journal.load(task.taskId());
    }

    /** 校验任务编号并独立提交尝试和现场，位置冲突时抛出业务异常。 */
    @Override
    public void Save(RunState state) {
        if (!task.taskId().equals(state.taskId())) {
            throw new BusinessException(TaskErrorCode.CHECKPOINT_MISMATCH);
        }
        journal.save(state);
    }
}
