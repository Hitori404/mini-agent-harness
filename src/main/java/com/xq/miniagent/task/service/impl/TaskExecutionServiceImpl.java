package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.model.RejectedModelReply;
import com.xq.miniagent.sandbox.SandboxSettings;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.TaskEventMapper;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.TaskExecutionService;
import com.xq.miniagent.task.service.TaskQueueService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;

/** 只允许当前启动时有效的调用者派发任务。所有最终状态与放行下一项共用一次事务。 */
@Service
public class TaskExecutionServiceImpl implements TaskExecutionService {
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final TaskQueueService queue;
    private final SessionStore sessions;
    private final ObjectMapper mapper;
    private final Set<String> activeOwners;
    private final long sandboxDelayMillis;
    private final TaskEventWriter events;
    private final TaskEventMapper eventRows;

    /** 提取本次启动时允许调度的身份集合，无需在后台携带调用密钥。 */
    public TaskExecutionServiceImpl(TaskMapper tasks, TaskStepMapper steps, TaskQueueService queue,
                                    SessionStore sessions, ObjectMapper mapper, CallerCredentials credentials,
                                    SandboxSettings sandbox, TaskEventWriter events, TaskEventMapper eventRows) {
        this.events = events;
        this.eventRows = eventRows;
        this.tasks = tasks;
        this.steps = steps;
        this.queue = queue;
        this.sessions = sessions;
        this.mapper = mapper;
        this.activeOwners = credentials.activeOwners();
        this.sandboxDelayMillis = sandbox.delay().toMillis();
    }

    /** {@inheritDoc} */
    @Override
    public List<String> listInterrupted() {
        return activeOwners.isEmpty() ? List.of() : tasks.listInterrupted(activeOwners);
    }

    /** {@inheritDoc} */
    @Override
    public List<String> listDue() {
        return activeOwners.isEmpty() ? List.of() : tasks.listDue(activeOwners);
    }

    /** {@inheritDoc} 先锁归属，再锁队列，最后由数据库按当前时间复核领取条件。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public TaskRecord claim(String taskId) {
        if (activeOwners.isEmpty()) {
            return null;
        }
        String sessionId = tasks.lockEligibleSession(taskId, activeOwners);
        if (sessionId == null || !queue.isHead(sessionId, taskId)) {
            return null;
        }
        boolean first = eventRows.firstClaim(taskId);
        if (tasks.claim(taskId) == 0) {
            return null;
        }
        if (first) {
            events.task(taskId, TaskEventType.TASK_STARTED);
        }
        return tasks.lockTask(taskId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void defer(TaskRecord task) {
        queue.requireHead(task);
        if (tasks.defer(task.taskId(), sandboxDelayMillis) != 1) {
            throw new BusinessException(TaskErrorCode.NOT_RUNNING);
        }
    }

    /** {@inheritDoc} 关联问答时以受理编号为准，不能使用本次轮询或恢复的追踪编号。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void complete(TaskRecord task, RunState state) {
        if (!task.taskId().equals(state.taskId()) || !queue.isHead(task.sessionId(), task.taskId())
                || state.phase() != RunState.Phase.FINISH) {
            throw new BusinessException(TaskErrorCode.NOT_COMPLETABLE);
        }
        String traceId = task.submissionTraceId();
        sessions.Save(task.sessionId(), state.context().memory(), state.Turn(traceId));
        if (tasks.complete(task.taskId(), mapper.writeValueAsString(state.Result(traceId))) != 1) {
            throw new BusinessException(TaskErrorCode.ALREADY_FINISHED);
        }
        events.terminal(task.taskId(), TaskEventType.TASK_SUCCEEDED, null);
        queue.advance(task);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void fail(TaskRecord task, String kind, String reason) {
        if (queue.isHead(task.sessionId(), task.taskId())) {
            failHead(task, kind, reason);
        }
    }

    /** {@inheritDoc} 先结算唯一的在途尝试，再汇总各步骤，最后推进队首。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void rejectModel(TaskRecord task, RejectedModelReply failure) {
        queue.requireHead(task);
        int changed = steps.rejectModel(task.taskId(), failure.Input(), failure.Output(),
                failure.Estimated(), failure.UnconfirmedCost());
        if (changed != 1) {
            throw new BusinessException(TaskErrorCode.MODEL_ATTEMPT_ENDED);
        }
        tasks.saveRejectedUsage(task.taskId(), failure.UnconfirmedCost());
        events.rejected(task.taskId(), failure);
        if (failure.RejectedByCheckpoint()) {
            failHead(task, "INVALID", "任务参数或技能无效。");
        } else {
            String message = switch (failure.getMessage()) {
                case "当前模型输入容量不足。", "达到模型轮次上限，最后一轮禁止调用工具",
                        "工具编号重复或未授权", "本次执行预算已用尽。", "模型服务拒收附件。" -> failure.getMessage();
                default -> "模型回复不可用。";
            };
            failHead(task, "UPSTREAM", message);
        }
    }

    /** 调用方已经持有队列锁。已离开运行状态时不能再改变队首。 */
    private void failHead(TaskRecord task, String kind, String reason) {
        if (tasks.fail(task.taskId(), kind, reason) == 1) {
            queue.advance(task);
            steps.failRunning(task.taskId());
            events.terminal(task.taskId(), TaskEventType.TASK_FAILED, null);
        }
    }
}
