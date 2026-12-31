package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.task.StepView;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.TaskSubmission;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.ApprovalService;
import com.xq.miniagent.task.service.TaskQueueService;
import com.xq.miniagent.task.service.TaskService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 协调普通调用者的受理、查询和取消，等待期间不持有数据库事务或队列锁。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskServiceImpl implements TaskService {
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final TaskQueueService queue;
    private final TaskWaiter waiter;
    private final ApprovalService approvals;
    private final TaskEventWriter events;

    /** {@inheritDoc} */
    @Override
    public TaskSubmission submit(AgentRequest request, String key, String traceId, String caller) {
        return submit(request, key, traceId, caller, null);
    }

    /** {@inheritDoc} */
    @Override
    public TaskSubmission submit(AgentRequest request, String key, String traceId, String caller, String confirmation) {
        if (key == null) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        return new TaskSubmission(accept(request, key, traceId, caller, confirmation), false);
    }

    /** {@inheritDoc} 由独立的队列服务提交受理事务后再启动等待。 */
    @Override
    public TaskSubmission run(AgentRequest request, String key, String traceId, String caller) {
        return run(request, key, traceId, caller, null);
    }

    /** {@inheritDoc} */
    @Override
    public TaskSubmission run(AgentRequest request, String key, String traceId, String caller, String confirmation) {
        TaskRecord initial = accept(request, key, traceId, caller, confirmation);
        TaskRecord current = waiter.await(initial, () -> getOwned(initial.taskId(), caller));
        boolean failedDuringWait = !initial.isTerminal() && "FAILED".equals(current.status());
        return new TaskSubmission(current, failedDuringWait);
    }

    private TaskRecord accept(AgentRequest request, String key, String traceId, String caller, String confirmation) {
        TaskRecord task = queue.enqueue(request, key, traceId, caller, confirmation);
        log.info("任务已受理 taskId={} status={}", task.taskId(), task.status());
        return task;
    }

    /** {@inheritDoc} */
    @Override
    public TaskRecord getOwned(String taskId, String caller) {
        TaskRecord task = tasks.getOwned(taskId, caller);
        if (task == null) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        return task;
    }

    /** {@inheritDoc} */
    @Override
    public List<StepView> listSteps(String taskId, String caller) {
        getOwned(taskId, caller);
        return steps.listSteps(taskId);
    }

    /** {@inheritDoc} */
    @Override
    public List<TaskRecord> listHistory(String sessionId, long after, int limit, String caller) {
        if (after < 0 || limit < 1 || limit > 100) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        return tasks.listHistory(sessionId, after, limit, caller);
    }

    /** {@inheritDoc} 先取队列锁再条件更新，已进入重试等待的任务也不得取消。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public TaskRecord cancel(String taskId, String caller) {
        TaskRecord task = getOwned(taskId, caller);
        if ("WAITING_APPROVAL".equals(task.status())) {
            return approvals.cancel(task, caller);
        }
        // CHAR 列比较可能忽略路径末尾的空格。锁内判断和条件更新都使用通过归属校验的实际编号。
        boolean head = queue.isHead(task.sessionId(), task.taskId());
        if (tasks.cancel(task.taskId()) != 1) {
            throw new BusinessException(TaskErrorCode.NOT_CANCELLABLE);
        }
        events.terminal(task.taskId(), TaskEventType.TASK_CANCELLED, null);
        if (head) {
            queue.advance(task);
        }
        return queue.getTask(task.taskId());
    }
}
