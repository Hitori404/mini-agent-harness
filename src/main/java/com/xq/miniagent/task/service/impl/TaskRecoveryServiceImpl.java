package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.mapper.StepAttempt;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.task.service.TaskQueueService;
import com.xq.miniagent.task.service.TaskRecoveryService;
import com.xq.miniagent.task.service.TaskRetryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/** 仅恢复上次实例中断的运行中任务，等待重试和人工核实的队首保持原位。 */
@Service
@RequiredArgsConstructor
public class TaskRecoveryServiceImpl implements TaskRecoveryService {
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final TaskQueueService queue;
    private final StepJournalService journal;
    private final TaskRetryService retry;

    /** {@inheritDoc} 已登记但没有结果的尝试必须先锁定并以原开始时间计算退避。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void recover(String taskId) {
        TaskRecord task = queue.getTask(taskId);
        try (TraceContext ignored = TraceContext.forTask(task.submissionTraceId(), taskId)) {
            if (!"RUNNING".equals(task.status()) || !queue.isHead(task.sessionId(), taskId)) {
                return;
            }
            RunState state = journal.load(taskId);
            LocalDateTime startedAt = state != null && state.started()
                    ? steps.lockRunningStart(StepAttempt.of(state)) : null;
            if (startedAt == null) {
                tasks.requeue(taskId);
            } else if (state.phase() == RunState.Phase.CALL_MODEL) {
                retry.retry(task, true, startedAt);
            } else {
                retry.handleLostTool(task, startedAt);
            }
        }
    }
}
