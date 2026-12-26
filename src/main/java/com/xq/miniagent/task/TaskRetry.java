package com.xq.miniagent.task;

import com.xq.miniagent.agent.RunState;
import java.time.LocalDateTime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 按当前步骤已尝试的次数决定退避时长，保留会话内原来的队首。 */
@Service
public class TaskRetry {
    private final JdbcClient jdbc;
    private final StepJournal journal;
    private final TaskRepository tasks;
    private final int limit;
    private final long delayMillis;

    /** 使用 jdbc、journal 和 tasks 原子登记失败。limit 不含首次请求，delayMillis 是首次等待时间。 */
    public TaskRetry(JdbcClient jdbc, StepJournal journal, TaskRepository tasks,
                     @Value("${agent.max-retries}") int limit, @Value("${agent.retry-delay-ms}") long delayMillis) {
        if (limit < 0 || limit > 20 || delayMillis < 0 || delayMillis > 86_400_000) {
            throw new IllegalArgumentException("重试次数或等待时间超出范围。");
        }
        this.jdbc = jdbc;
        this.journal = journal;
        this.tasks = tasks;
        this.limit = limit;
        this.delayMillis = delayMillis;
    }

    /** 关闭 task 当前尝试，保留未确认费用 unconfirmedCost。停机时以 interruptedAt 为退避起点。 */
    @Transactional
    public void Retry(TaskRecord task, boolean unconfirmedCost, LocalDateTime interruptedAt) {
        if (!tasks.IsHead(task.sessionId(), task.taskId())) {
            throw new TaskConflict("任务已离开队首。");
        }
        RunState state = journal.Load(task.taskId());
        if (unconfirmedCost) {
            state = state.WithUnconfirmedCost();
        }
        boolean exhausted = state.attempt() > limit;
        String outcome = exhausted ? "FAILED" : "RETRY";
        int count = jdbc.sql("""
                UPDATE agent_task_step SET status=?,unconfirmed_cost=?,finished_at=CURRENT_TIMESTAMP(6)
                WHERE task_id=? AND step_no=? AND attempt_no=? AND status='RUNNING'
                """).params(outcome, unconfirmedCost, state.taskId(), state.step(), state.attempt()).update();
        if (count != 1) {
            throw new TaskConflict("该次尝试已结束。");
        }
        long delayMicros = 1000L * delayMillis * (1L << (state.attempt() - 1));
        count = jdbc.sql("""
                UPDATE agent_task SET status=?,
                    checkpoint_json=IF(?,JSON_SET(checkpoint_json,'$.unconfirmedCost',CAST('true' AS JSON)),checkpoint_json),
                    unconfirmed_cost=?,
                    retry_count=retry_count+?, next_retry_at=TIMESTAMPADD(MICROSECOND,?,COALESCE(?,CURRENT_TIMESTAMP(6))),
                    error_message=?,failure_kind=?
                WHERE task_id=? AND status='RUNNING'
                """).params(exhausted ? "FAILED" : "PENDING", unconfirmedCost, state.unconfirmedCost(),
                exhausted ? 0 : 1, delayMicros, interruptedAt, exhausted ? "已达到重试上限。" : null,
                exhausted ? "UPSTREAM" : null, task.taskId()).update();
        if (count != 1) {
            throw new TaskConflict("任务已结束。");
        }
        if (exhausted) {
            tasks.Advance(task);
        }
    }

    /** 对 task 丢失的工具响应按原声明处理，中断时间 interruptedAt 用于计算重试期限。 */
    @Transactional
    public void LostTool(TaskRecord task, LocalDateTime interruptedAt) {
        if (!tasks.IsHead(task.sessionId(), task.taskId())) {
            throw new TaskConflict("任务已离开队首。");
        }
        RunState state = journal.Load(task.taskId());
        var identity = state.identities().get(state.Call().name());
        String status = jdbc.sql("""
                SELECT status FROM agent_task_step WHERE task_id=? AND step_no=? AND attempt_no=? FOR UPDATE
                """).params(task.taskId(), state.step(), state.attempt()).query(String.class).single();
        if ("RUNNING".equals(status) && identity != null && identity.CanRetry()) {
            Retry(task, false, interruptedAt);
            return;
        }
        int changed = jdbc.sql("""
                UPDATE agent_task_step SET status='UNKNOWN', finished_at=CURRENT_TIMESTAMP(6)
                WHERE task_id=? AND step_no=? AND attempt_no=? AND status IN ('RUNNING','RETRY')
                """).params(task.taskId(), state.step(), state.attempt()).update();
        if (changed != 1 || jdbc.sql("""
                UPDATE agent_task SET status='UNKNOWN',error_message='工具操作结果待核实。'
                WHERE task_id=? AND status='RUNNING'
                """).param(task.taskId()).update() != 1) {
            throw new TaskConflict("该次工具尝试已处理。");
        }
    }
}
