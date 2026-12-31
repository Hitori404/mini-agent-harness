package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.sandbox.entity.SandboxBinding;
import com.xq.miniagent.sandbox.mapper.SandboxBindingMapper;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.mapper.StepAttempt;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.task.service.TaskQueueService;
import com.xq.miniagent.task.service.TaskRecoveryService;
import com.xq.miniagent.task.service.TaskRetryService;
import com.xq.miniagent.tool.ToolResult;
import com.xq.miniagent.workbench.mapper.VersionMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.Set;

/** 仅恢复上次实例中断的运行中任务，等待重试和人工核实的队首保持原位。 */
@Service
@RequiredArgsConstructor
public class TaskRecoveryServiceImpl implements TaskRecoveryService {
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final TaskQueueService queue;
    private final StepJournalService journal;
    private final TaskRetryService retry;
    private final SandboxBindingMapper bindings;
    private final VersionMapper versions;
    private final ObjectMapper mapper;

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
            } else if (state.request().options() != null && versions.receipt(state.ExecutionContext()) != null) {
                ToolResult result = new ToolResult(state.Call().id(), true, versions.receipt(state.ExecutionContext()));
                journal.save(state.AfterTool(result, state.Call().name()));
                if (!tasks.hasStop(taskId)) {
                    tasks.requeue(taskId);
                }
            } else if (hasWriteReceipt(task, state)) {
                String path = mapper.readTree(state.Call().argumentsJson()).get("path").stringValue();
                ToolResult result = new ToolResult(state.Call().id(), true, "已写入 " + path);
                journal.save(state.AfterTool(result, state.Call().name()));
                if (!tasks.hasStop(taskId)) {
                    tasks.requeue(taskId);
                }
            } else {
                retry.handleLostTool(task, startedAt);
            }
        }
    }

    /** 仅恢复原子替换后已经提交了回执的同一次写入。仅文件内容相同不足以证明本次曾执行。 */
    private boolean hasWriteReceipt(TaskRecord task, RunState state) {
        if (!Set.of("write_file", "edit_file").contains(state.Call().name())) {
            return false;
        }
        SandboxBinding binding = bindings.selectById(task.sessionId());
        return binding != null && binding.hasReceipt(state.ExecutionContext());
    }
}
