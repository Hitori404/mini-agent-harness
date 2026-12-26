package com.xq.miniagent.task;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.session.SessionStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 最终答复与会话队列共用一次事务，失败时保留原来的队首。 */
@Service
public class TaskCompletionService {
    private final TaskRepository tasks;
    private final SessionStore sessions;
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    /** 绑定任务 tasks、会话 sessions、连接 jdbc 和结果编码器 mapper。 */
    public TaskCompletionService(TaskRepository tasks, SessionStore sessions, JdbcClient jdbc, ObjectMapper mapper) {
        this.tasks = tasks;
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** 确认 task 和最终现场 state 属于同一个运行中的队首，再保存问答、结果和新队首。 */
    @Transactional
    public void Complete(TaskRecord task, RunState state) {
        if (!task.taskId().equals(state.taskId()) || !tasks.IsHead(task.sessionId(), task.taskId())
                || state.phase() != RunState.Phase.FINISH) {
            throw new TaskConflict("无法提交当前任务。");
        }
        sessions.Save(task.sessionId(), state.context().memory(), state.Turn());
        int count = jdbc.sql("""
                UPDATE agent_task SET status='SUCCEEDED', phase='FINISH', result_json=?,
                    turn_id=(SELECT turn_id FROM agent_turn WHERE session_id=? AND trace_id=?)
                WHERE task_id=? AND status='RUNNING' AND phase='FINISH'
                """).params(mapper.writeValueAsString(state.Result()), task.sessionId(), task.taskId(), task.taskId())
                .update();
        if (count != 1) {
            throw new TaskConflict("任务已结束。");
        }
        tasks.Advance(task);
    }
}
