package com.xq.miniagent.task;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.tool.ToolResult;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 管理员只能核实仍处于 UNKNOWN 的队首及其当前尝试。 */
@Service
public class ResolutionService {
    private final JdbcClient jdbc;
    private final TaskRepository tasks;
    private final StepJournal journal;
    private final ObjectMapper mapper;

    /** 通过 jdbc 同步更新 tasks、journal 和 mapper 编码的补录结果。 */
    public ResolutionService(JdbcClient jdbc, TaskRepository tasks, StepJournal journal, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.journal = journal;
        this.mapper = mapper;
    }

    /** 对 taskId 应用 resolution，原子记录依据和执行位置，返回已生效的任务状态。 */
    @Transactional
    public TaskRecord Resolve(String taskId, Resolution resolution) {
        TaskRecord task = tasks.Get(taskId);
        if (!"UNKNOWN".equals(task.status()) || !tasks.IsHead(task.sessionId(), taskId)) {
            throw new TaskConflict("当前任务无需人工核实。");
        }
        resolution.Validate();
        journal.CheckContent(resolution.reason());
        RunState before = journal.Load(taskId);
        if (!resolution.operationId().equals(before.operationId()) || resolution.attemptNo() != before.attempt()) {
            throw new TaskConflict("待核实的操作或尝试已改变。");
        }
        RunState after = before;
        String status;
        String result = null;
        switch (resolution.decision()) {
            case CONFIRM:
                ToolResult confirmed = new ToolResult(before.Call().id(), true, resolution.result());
                after = before.AfterTool(confirmed, before.Call().name());
                result = mapper.writeValueAsString(confirmed);
                status = "CONFIRMED";
                break;
            case RETRY:
                after = before.ApprovedRetry();
                status = "RETRY_APPROVED";
                break;
            case TERMINATE:
                status = "TERMINATED";
                break;
            default:
                throw new IllegalArgumentException("无效的处理决定。");
        }
        int updated = jdbc.sql("""
                UPDATE agent_task_step SET decision=?, resolution_reason=?, resolved_at=CURRENT_TIMESTAMP(6),
                    result_json=?, status=?
                WHERE task_id=? AND step_no=? AND attempt_no=? AND status='UNKNOWN' AND decision IS NULL
                """).params(resolution.decision().name(), resolution.reason(), result, status, taskId,
                before.step(), before.attempt()).update();
        boolean terminate = resolution.decision() == Resolution.Decision.TERMINATE;
        if (updated != 1 || jdbc.sql("""
                UPDATE agent_task SET status=?, phase=?, checkpoint_json=COALESCE(?,checkpoint_json), next_retry_at=CURRENT_TIMESTAMP(6),
                    error_message=?, failure_kind=? WHERE task_id=? AND status='UNKNOWN'
                """).params(terminate ? "FAILED" : "PENDING", after.phase().name(), terminate ? null : journal.Encode(after),
                terminate ? "管理员终止了任务。" : null, terminate ? "TERMINATED" : null, taskId).update() != 1) {
            throw new TaskConflict("该操作已核实。");
        }
        if (terminate) {
            tasks.Advance(task);
        }
        return tasks.Get(taskId);
    }
}
