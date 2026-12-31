package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.AgentOptions;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.model.RejectedModelReply;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.TaskEventMapper;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.vo.TaskEventVO.Usage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.BigInteger;

/** 只能加入业务事务，禁止在此发送网络消息。构造事件时不接受工具参数、异常或响应正文。 */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
class TaskEventWriter {
    private final TaskEventMapper events;
    private final TaskMapper tasks;
    private final ObjectMapper mapper;
    private final CheckpointCodec codec;

    void task(String id, TaskEventType type) {
        append(id, type, type.getMessage(), null, null, null);
    }

    void terminal(String id, TaskEventType type, String approvalId) {
        TaskEventMapper.Totals totals = events.totals(id);
        RunState state = codec.decode(tasks.readCheckpoint(id, false));
        AgentOptions options = state == null ? null : state.options();
        // 多轮被拒收的用量之和可能超出 long，不能因为生成时间线导致任务失败事务回滚。
        BigDecimal cost = null;
        if (options != null && options.inputPrice() != null && options.outputPrice() != null
                && totals.inputTokens() != null && totals.outputTokens() != null) {
            BigDecimal input = options.inputPrice().multiply(new BigDecimal(totals.inputTokens()));
            BigDecimal output = options.outputPrice().multiply(new BigDecimal(totals.outputTokens()));
            cost = input.add(output).movePointLeft(6);
        }
        Usage usage = new Usage(totals.inputTokens(), totals.outputTokens(), cost, totals.estimated(),
                totals.unconfirmedCost());
        append(id, type, type.getMessage(), null, approvalId, usage);
    }

    void started(RunState state) {
        TaskEventType type = state.phase() == RunState.Phase.CALL_MODEL
                ? TaskEventType.MODEL_STARTED : TaskEventType.TOOL_STARTED;
        append(state.taskId(), type, type.getMessage(), state, null, null);
    }

    void completed(RunState before, RunState after) {
        if (before.phase() == RunState.Phase.CALL_MODEL) {
            ModelReply reply = after.reply();
            Usage usage = usage(before.options(), reply.inputTokens(), reply.outputTokens(), reply.estimated(), false);
            append(before.taskId(), TaskEventType.MODEL_COMPLETED, TaskEventType.MODEL_COMPLETED.getMessage(),
                    before, null, usage);
        } else {
            TaskEventType type = after.toolResult().success() ? TaskEventType.TOOL_COMPLETED : TaskEventType.TOOL_FAILED;
            append(before.taskId(), type, type.getMessage(), before, null, null);
        }
    }

    void rejected(String id, RejectedModelReply failure) {
        RunState state = codec.decode(tasks.readCheckpoint(id, false));
        Usage usage = usage(state.options(), failure.Input(), failure.Output(), failure.Estimated(),
                failure.UnconfirmedCost());
        append(id, TaskEventType.MODEL_COMPLETED, "模型回复未通过校验", state, null, usage);
    }

    void required(RunState state, String approvalId) {
        TaskEventType type = TaskEventType.APPROVAL_REQUIRED;
        append(state.taskId(), type, type.getMessage(), state, approvalId, null);
    }

    void decided(RunState state, String approvalId, boolean approved) {
        append(state.taskId(), TaskEventType.APPROVAL_DECIDED, approved ? "所有者已批准" : "所有者已拒绝",
                state, approvalId, null);
    }

    void retry(RunState state, long delayMillis, boolean unconfirmed) {
        Usage unknown = state.phase() == RunState.Phase.CALL_MODEL
                ? new Usage(null, null, null, false, unconfirmed) : null;
        append(state.taskId(), TaskEventType.RETRY_SCHEDULED, "已安排 " + delayMillis + " 毫秒后重试",
                state, null, unknown);
    }

    void resolution(RunState state, String result) {
        TaskEventType type = result == null ? TaskEventType.RESOLUTION_REQUIRED : TaskEventType.RESOLUTION_COMPLETED;
        append(state.taskId(), type, result == null ? type.getMessage() : result, state, null, null);
    }

    private Usage usage(AgentOptions options, Long input, Long output, boolean estimated, boolean unconfirmed) {
        BigDecimal cost = options == null || input == null || output == null ? null : options.Cost(input, output);
        return new Usage(input == null ? null : BigInteger.valueOf(input),
                output == null ? null : BigInteger.valueOf(output), cost, estimated, unconfirmed);
    }

    /** 只记录已登记的别名，未知工具不能把模型给出的任意名称写入时间线。 */
    private void append(String id, TaskEventType type, String message, RunState state, String approvalId, Usage usage) {
        String tool = null;
        if (state != null && state.phase() == RunState.Phase.EXECUTE_TOOL && state.CurrentIdentity() != null) {
            tool = state.CurrentIdentity().definition().name();
            if (!tool.matches("[a-zA-Z0-9_-]{1,64}")) {
                tool = null;
            }
        }
        Integer attempt = state == null || approvalId != null ? null : state.attempt();
        TaskEventMapper.Entry entry = new TaskEventMapper.Entry(id, type, message, state == null ? null : state.round(),
                state == null ? null : state.step(), attempt, tool, approvalId,
                usage == null ? null : mapper.writeValueAsString(usage));
        events.advance(id);
        if (events.append(entry) != 1) {
            throw new IllegalStateException("无法保存进度事件。");
        }
    }
}
