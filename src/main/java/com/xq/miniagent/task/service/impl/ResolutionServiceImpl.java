package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.dto.ResolutionDTO;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.StepAttempt;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskResolutionUpdate;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.ResolutionService;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.task.service.TaskQueueService;
import com.xq.miniagent.tool.ToolResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 人工决定、步骤记录和后续执行位置必须全部成功或一起回滚。 */
@Service
@RequiredArgsConstructor
public class ResolutionServiceImpl implements ResolutionService {
    private final TaskQueueService queue;
    private final StepJournalService journal;
    private final CheckpointCodec codec;
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final ObjectMapper mapper;
    private final TaskEventWriter events;

    /** {@inheritDoc} 按原顺序先确认任务需要核实，再校验理由和安全声明。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public TaskRecord resolve(String taskId, ResolutionDTO resolution) {
        TaskRecord task = queue.getTask(taskId);
        if (!"UNKNOWN".equals(task.status()) || !queue.isHead(task.sessionId(), taskId)) {
            throw new BusinessException(TaskErrorCode.NO_RESOLUTION_REQUIRED);
        }
        boolean stopped = tasks.hasStop(taskId);
        if (stopped && resolution.decision() == ResolutionDTO.Decision.RETRY) {
            throw new BusinessException(TaskErrorCode.NO_RESOLUTION_REQUIRED);
        }
        resolution.validate();
        codec.checkContent(resolution.reason());
        RunState before = journal.load(taskId);
        if (!resolution.operationId().equals(before.operationId()) || resolution.attemptNo() != before.attempt()) {
            throw new BusinessException(TaskErrorCode.STALE_RESOLUTION);
        }
        ResolutionOutcome outcome = applyDecision(before, resolution);
        int changed = steps.resolve(StepAttempt.of(before), resolution.decision().name(), resolution.reason(),
                outcome.resultJson(), outcome.stepStatus());
        boolean terminate = resolution.decision() == ResolutionDTO.Decision.TERMINATE;
        TaskResolutionUpdate update = stopped
                ? new TaskResolutionUpdate(taskId, "CANCELLED", outcome.state().phase().name(),
                        terminate ? null : codec.encode(outcome.state()), null, null)
                : taskUpdate(taskId, outcome.state(), terminate);
        if (changed != 1 || tasks.applyResolution(update) != 1) {
            throw new BusinessException(TaskErrorCode.ALREADY_RESOLVED);
        }
        events.resolution(before, switch (resolution.decision()) {
            case CONFIRM -> "管理员已补录结果";
            case RETRY -> "管理员已允许安全重试";
            case TERMINATE -> "管理员已终止任务";
        });
        if (terminate || stopped) {
            events.terminal(taskId, stopped ? TaskEventType.TASK_CANCELLED : TaskEventType.TASK_FAILED, null);
            queue.advance(task);
        }
        return queue.getTask(taskId);
    }

    /** 补录沿用原始调用编号。重试保持当前尝试编号，直到实际执行才递增。 */
    private ResolutionOutcome applyDecision(RunState before, ResolutionDTO resolution) {
        return switch (resolution.decision()) {
            case CONFIRM -> {
                ToolResult result = new ToolResult(before.Call().id(), true, resolution.result());
                RunState after = before.AfterTool(result, before.Call().name());
                yield new ResolutionOutcome(after, "CONFIRMED", mapper.writeValueAsString(result));
            }
            case RETRY -> new ResolutionOutcome(before.ApprovedRetry(), "RETRY_APPROVED", null);
            case TERMINATE -> new ResolutionOutcome(before, "TERMINATED", null);
        };
    }

    /** 终止时不重新编码旧检查点，避免调低容量上限后无法结束任务。 */
    private TaskResolutionUpdate taskUpdate(String taskId, RunState state, boolean terminate) {
        if (terminate) {
            return new TaskResolutionUpdate(taskId, "FAILED", state.phase().name(), null,
                    "管理员终止了任务。", "TERMINATED");
        }
        return new TaskResolutionUpdate(taskId, "PENDING", state.phase().name(), codec.encode(state), null, null);
    }

    /** 保存决定产生的执行位置、步骤状态和可空的补录结果。 */
    private record ResolutionOutcome(RunState state, String stepStatus, String resultJson) {
    }
}
