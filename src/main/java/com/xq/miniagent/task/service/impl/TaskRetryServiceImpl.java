package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.StepAttempt;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskRetryUpdate;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.task.service.TaskQueueService;
import com.xq.miniagent.task.service.TaskRetryService;
import com.xq.miniagent.tool.ToolIdentity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/** 按当前步骤的尝试次数退避。重试时保留队首，达到上限才结束任务并放行。 */
@Service
public class TaskRetryServiceImpl implements TaskRetryService {
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final TaskQueueService queue;
    private final StepJournalService journal;
    private final int maxRetries;
    private final long delayMillis;
    private final TaskEventWriter events;

    /** 重试上限不含首次尝试。超出原有配置范围时拒绝启动，避免退避乘法溢出。 */
    public TaskRetryServiceImpl(TaskMapper tasks, TaskStepMapper steps, TaskQueueService queue,
                                StepJournalService journal, @Value("${agent.max-retries}") int maxRetries,
                                @Value("${agent.retry-delay-ms}") long delayMillis, TaskEventWriter events) {
        this.events = events;
        if (maxRetries < 0 || maxRetries > 20 || delayMillis < 0 || delayMillis > 86_400_000) {
            throw new IllegalArgumentException("重试次数或等待时间超出范围。");
        }
        this.tasks = tasks;
        this.steps = steps;
        this.queue = queue;
        this.journal = journal;
        this.maxRetries = maxRetries;
        this.delayMillis = delayMillis;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void retry(TaskRecord task, boolean unconfirmedCost, LocalDateTime interruptedAt) {
        queue.requireHead(task);
        closeAttempt(task, journal.load(task.taskId()), unconfirmedCost, interruptedAt);
    }

    /** {@inheritDoc} 核对步骤时使用锁定读，避免对已转入重试的尝试再次自动重放。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void handleLostTool(TaskRecord task, LocalDateTime interruptedAt) {
        queue.requireHead(task);
        RunState state = journal.load(task.taskId());
        ToolIdentity identity = state.CurrentIdentity();
        StepAttempt attempt = StepAttempt.of(state);
        String status = steps.lockStatus(attempt);
        if ("RUNNING".equals(status) && identity != null && identity.CanRetry() && !tasks.hasStop(task.taskId())) {
            closeAttempt(task, state, false, interruptedAt);
            return;
        }
        if (steps.markUnknown(attempt) != 1 || tasks.markUnknown(task.taskId()) != 1) {
            throw new BusinessException(TaskErrorCode.TOOL_ATTEMPT_HANDLED);
        }
        events.resolution(state, null);
    }

    /** 已持有队列锁。费用按任务累计，步骤只记录这一次是否可能额外计费。 */
    private void closeAttempt(TaskRecord task, RunState state, boolean unconfirmedCost, LocalDateTime interruptedAt) {
        boolean exhausted = state.attempt() > maxRetries;
        String outcome = exhausted ? "FAILED" : "RETRY";
        if (steps.closeAttempt(StepAttempt.of(state), outcome, unconfirmedCost) != 1) {
            throw new BusinessException(TaskErrorCode.ATTEMPT_ENDED);
        }
        // 首次失败使用配置的毫秒数，之后每次翻倍，换算为数据库时间函数使用的微秒。
        long delayMicros = 1000L * delayMillis * (1L << (state.attempt() - 1));
        TaskRetryUpdate update = new TaskRetryUpdate(task.taskId(), exhausted ? "FAILED" : "PENDING",
                unconfirmedCost, unconfirmedCost || state.unconfirmedCost(), exhausted ? 0 : 1,
                delayMicros, interruptedAt, exhausted ? "已达到重试上限。" : null, exhausted ? "UPSTREAM" : null);
        if (tasks.applyRetry(update) != 1) {
            throw new BusinessException(TaskErrorCode.ALREADY_FINISHED);
        }
        if (exhausted) {
            events.terminal(task.taskId(), TaskEventType.TASK_FAILED, null);
            queue.advance(task);
        } else {
            events.retry(state, delayMicros / 1000, unconfirmedCost);
        }
    }
}
