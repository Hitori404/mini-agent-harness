package com.xq.miniagent.task;

import com.xq.miniagent.agent.RunState;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/** 只在单实例启动时核对上次停机留下的执行记录，不处理等待重试和待核实的队首。 */
@Service
public class TaskRecovery {
    private final JdbcClient jdbc;
    private final TaskRepository tasks;
    private final StepJournal journal;
    private final TaskRetry retry;

    /** 通过 jdbc 和 tasks 访问中断任务，按 journal 的最后现场应用 retry 策略。 */
    public TaskRecovery(JdbcClient jdbc, TaskRepository tasks, StepJournal journal, TaskRetry retry) {
        this.jdbc = jdbc;
        this.tasks = tasks;
        this.journal = journal;
        this.retry = retry;
    }

    /** 只选择上次进程已取得执行权的任务编号。 */
    public List<String> InterruptedTasks() {
        return jdbc.sql("SELECT task_id FROM agent_task WHERE status='RUNNING'").query(String.class).list();
    }

    /** 按 taskId 独立恢复队首，未登记的步骤交给下一次扫描，已登记的无结果尝试按安全性处理。 */
    @Transactional
    public void Recover(String taskId) {
        TaskRecord task = tasks.Get(taskId);
        if (!"RUNNING".equals(task.status()) || !tasks.IsHead(task.sessionId(), taskId)) {
            return;
        }
        RunState state = journal.Load(taskId);
        if (state != null && state.started()) {
            LocalDateTime start = jdbc.sql("""
                    SELECT started_at FROM agent_task_step
                    WHERE task_id=? AND step_no=? AND attempt_no=? AND status='RUNNING' FOR UPDATE
                    """).params(taskId, state.step(), state.attempt()).query(LocalDateTime.class).optional().orElse(null);
            if (start != null) {
                if (state.phase() == RunState.Phase.CALL_MODEL) {
                    retry.Retry(task, true, start);
                } else {
                    retry.LostTool(task, start);
                }
                return;
            }
        }
        jdbc.sql("UPDATE agent_task SET status='PENDING' WHERE task_id=? AND status='RUNNING'")
                .param(taskId).update();
    }
}
