package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.sandbox.AnalysisSandbox;
import com.xq.miniagent.task.AnswerHub;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.ApprovalMapper;
import com.xq.miniagent.task.mapper.SessionOwnerMapper;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.StopService;
import com.xq.miniagent.task.service.TaskQueueService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 停止与完成按队列锁串行裁决，工具执行期间只登记意图，不抢先交接。 */
@Service
@RequiredArgsConstructor
public class StopServiceImpl implements StopService {
    private final TaskMapper tasks;
    private final SessionOwnerMapper owners;
    private final TaskQueueService queue;
    private final TaskStepMapper steps;
    private final ApprovalMapper approvals;
    private final TaskEventWriter events;
    private final AnswerHub previews;
    private final AnalysisSandbox analysis;
    private final TransactionTemplate transaction;

    /** {@inheritDoc} */
    @Override
    public TaskRecord stop(String taskId, String caller) {
        TaskRecord task = tasks.getOwned(taskId, caller);
        if (task == null) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        TaskRecord result = transaction.execute(tx -> request(task, caller));
        if (result != null && Boolean.TRUE.equals(result.stopRequested())) {
            previews.interrupt(task.taskId());
            analysis.stop(task.taskId());
        }
        return result;
    }

    private TaskRecord request(TaskRecord task, String caller) {
        if (!caller.equals(owners.selectOwnerForUpdate(task.sessionId()).orElse(null))) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        String id = task.taskId();
        boolean head = queue.isHead(task.sessionId(), id);
        TaskRecord current = tasks.lockTask(id);
        if (current.isTerminal() || Boolean.TRUE.equals(current.stopRequested())) {
            return current;
        }
        String visible = previews.snapshot(id).text();
        tasks.requestStop(id, visible.isBlank() ? null : visible);
        if (!"UNKNOWN".equals(current.status()) && !tasks.runningTool(id)) {
            if (current.approvalId() != null) {
                approvals.invalidate(current.approvalId(), "所有者已停止任务。");
            }
            boolean uncertain = steps.rejectModel(id, null, null, false, true) == 1;
            tasks.saveRejectedUsage(id, uncertain);
            if (tasks.finishStop(id) != 1) {
                throw new BusinessException(TaskErrorCode.ALREADY_FINISHED);
            }
            events.terminal(id, TaskEventType.TASK_CANCELLED, current.approvalId());
            if (head) {
                queue.advance(current);
            }
        }
        return tasks.lockTask(id);
    }
}
