package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.model.RejectedModelReply;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.task.convert.TaskPersistenceConverter;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.mapper.StepAttempt;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.tool.ToolDefinition;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

/** 每次外部调用前后分别提交短事务，使重启时能区分未调用、在途和已完成。 */
@Service
@RequiredArgsConstructor
public class StepJournalServiceImpl implements StepJournalService {
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final TaskPersistenceConverter converter;
    private final CheckpointCodec codec;
    private final ObjectMapper mapper;
    private final TaskEventWriter events;

    /** {@inheritDoc} 恢复和重试沿用普通读取，不提前获取任务行锁。 */
    @Override
    public RunState load(String taskId) {
        return readCheckpoint(taskId, false);
    }

    /** 现场只能定位本任务的步骤。存量 JSON 与数据库主键不符时停止写入，不能跟随错误编号处理其他任务。 */
    private RunState readCheckpoint(String taskId, boolean lock) {
        RunState state = codec.decode(tasks.readCheckpoint(taskId, lock));
        if (state != null && !taskId.equals(state.taskId())) {
            throw new BusinessException(TaskErrorCode.CHECKPOINT_MISMATCH);
        }
        return state;
    }

    /** {@inheritDoc} 在锁定任务后再读取执行位置，防止迟到的尝试覆盖新进度。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void save(RunState state) {
        String json = encodeCheckpoint(state);
        RunState previous = readCheckpoint(state.taskId(), true);
        if (state.started()) {
            begin(previous, state);
        } else {
            finish(previous, state);
        }
        if (tasks.saveCheckpoint(state.taskId(), state.phase().name(), json) != 1) {
            throw new BusinessException(TaskErrorCode.NOT_RUNNING);
        }
        if (state.started()) {
            events.started(state);
        } else {
            events.completed(previous, state);
        }
    }

    /** 工具结果中也保留上一次模型回复，只有刚收到的模型回复被拒收时才结算本轮用量。 */
    private String encodeCheckpoint(RunState state) {
        try {
            return codec.encode(state);
        } catch (IllegalArgumentException exception) {
            if (!state.started() && state.toolResult() == null && state.reply() != null) {
                throw new RejectedModelReply(state.reply());
            }
            throw exception;
        }
    }

    /** 同一步重试只递增尝试号。第一次执行从第一步、第一次尝试开始。 */
    private void begin(RunState previous, RunState state) {
        int expectedStep = previous == null ? 1 : previous.step();
        int lastAttempt = previous == null ? 0 : previous.attempt();
        if (state.step() != expectedStep || state.attempt() != lastAttempt + 1
                || (previous != null && previous.phase() != state.phase())) {
            throw new BusinessException(TaskErrorCode.POSITION_CHANGED);
        }
        String request = state.phase() == RunState.Phase.CALL_MODEL
                ? mapper.writeValueAsString(new ModelRequest(state.input(), state.AvailableTools()))
                : mapper.writeValueAsString(state.Call());
        steps.insert(converter.toRunningStep(state, request));
    }

    /** 只结束之前已登记的同一次尝试，工具失败仍作为可反馈给模型的正常步骤结果。 */
    private void finish(RunState previous, RunState state) {
        if (previous == null || !previous.started() || previous.step() + 1 != state.step()) {
            throw new BusinessException(TaskErrorCode.STEP_NOT_STARTED);
        }
        ModelReply reply = previous.phase() == RunState.Phase.CALL_MODEL ? state.reply() : null;
        String status = reply == null && !state.toolResult().success() ? "TOOL_ERROR" : "SUCCEEDED";
        String result = mapper.writeValueAsString(reply == null ? state.toolResult() : reply);
        if (steps.finish(StepAttempt.of(previous), status, result, reply) != 1) {
            throw new BusinessException(TaskErrorCode.STEP_ENDED);
        }
    }

    /** 固定模型步骤持久化的请求结构，工具参数仍按工具定义处理。 */
    private record ModelRequest(List<ChatMessage> messages, List<ToolDefinition> tools) {
    }
}
