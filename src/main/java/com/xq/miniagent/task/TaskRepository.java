package com.xq.miniagent.task;

import com.xq.miniagent.agent.AgentRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/** 在同一会话队列行上串行分配受理序号，所有事务都在外部调用之前提交。 */
@Repository
public class TaskRepository {
    private static final String selectTask = """
            SELECT task_id, submission_trace_id, session_id, sequence_no, status, phase, request_json, result_json, error_message, failure_kind,
                   unconfirmed_cost, retry_count, next_retry_at
            FROM agent_task
            """;
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    /** 用 jdbc 读写队列，mapper 转换请求与结果。 */
    public TaskRepository(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /** 根据 taskId 查询一项任务，未知编号时报告不存在。 */
    public TaskRecord Get(String taskId) {
        return jdbc.sql(selectTask + " WHERE task_id=?").param(taskId).query(TaskRecord.class)
                .optional().orElseThrow();
    }

    /** 在 request 的会话内按 key 判重，原子写入首次请求 traceId、内容、受理序号和队首。 */
    @Transactional
    public TaskRecord Submit(AgentRequest request, String key, String traceId) {
        request.Validate();
        if (key != null && !key.matches("[!-~]{1,128}")) {
            throw new IllegalArgumentException("幂等键必须为 1 至 128 个可见 ASCII 字符。");
        }
        String session = request.sessionId();
        jdbc.sql("""
                INSERT INTO agent_session_queue (session_id) VALUES (?)
                ON DUPLICATE KEY UPDATE session_id = session_id
                """).param(session).update();
        long sequence = jdbc.sql("SELECT next_sequence FROM agent_session_queue WHERE session_id=? FOR UPDATE")
                .param(session).query(Long.class).single();
        if (key != null) {
            TaskRecord previous = jdbc.sql(selectTask + " WHERE session_id=? AND idempotency_key=?")
                    .params(session, key).query(TaskRecord.class).optional().orElse(null);
            if (previous != null) {
                if (!request.equals(mapper.readValue(previous.requestJson(), AgentRequest.class))) {
                    throw new TaskConflict("幂等键已用于不同请求。");
                }
                return previous;
            }
        }
        String taskId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO agent_task(task_id,submission_trace_id,session_id,sequence_no,idempotency_key,request_json,status)
                VALUES(?,?,?,?,?,?,'PENDING')
                """).params(taskId, traceId, session, sequence, key, mapper.writeValueAsString(request)).update();
        jdbc.sql("""
                UPDATE agent_session_queue SET next_sequence=next_sequence+1,
                    head_task_id=COALESCE(head_task_id,?) WHERE session_id=?
                """).params(taskId, session).update();
        return Get(taskId);
    }

    /** 取一批已经到期的队首编号，扫描本身不占用执行权。 */
    public java.util.List<String> Due() {
        return jdbc.sql("""
                SELECT t.task_id FROM agent_task t JOIN agent_session_queue q ON q.head_task_id=t.task_id
                WHERE t.status='PENDING' AND t.next_retry_at<=CURRENT_TIMESTAMP(6)
                ORDER BY t.next_retry_at LIMIT 32
                """).query(String.class).list();
    }

    /** 仅在 taskId 仍是到期队首时启动并返回任务，竞争失败返回 null。 */
    @Transactional
    public TaskRecord Claim(String taskId) {
        String session = Get(taskId).sessionId();
        if (!IsHead(session, taskId)) {
            return null;
        }
        int count = jdbc.sql("""
                UPDATE agent_task SET status='RUNNING', started=TRUE
                WHERE task_id=? AND status='PENDING' AND next_retry_at<=CURRENT_TIMESTAMP(6)
                """).param(taskId).update();
        if (count == 0) {
            return null;
        }
        return jdbc.sql(selectTask + " WHERE task_id=? FOR UPDATE").param(taskId).query(TaskRecord.class).single();
    }

    /** 锁定 session 的队列，确认 taskId 是否在队首。调用方必须处于事务内。 */
    public boolean IsHead(String session, String taskId) {
        String head = jdbc.sql("""
                SELECT COALESCE(head_task_id,'') FROM agent_session_queue WHERE session_id=? FOR UPDATE
                """).param(session).query(String.class).single();
        return taskId.equals(head);
    }

    /** 当前 task 已结束。在原事务内将队首先后交给下一项未结束的任务或置空。 */
    public void Advance(TaskRecord task) {
        String next = jdbc.sql("""
                SELECT task_id FROM agent_task WHERE session_id=? AND sequence_no>?
                AND status NOT IN ('CANCELLED','FAILED','SUCCEEDED')
                ORDER BY sequence_no LIMIT 1 FOR UPDATE
                """).params(task.sessionId(), task.sequenceNo()).query(String.class).optional().orElse(null);
        int count = jdbc.sql("""
                UPDATE agent_session_queue SET head_task_id=? WHERE session_id=? AND head_task_id=?
                """).params(next, task.sessionId(), task.taskId()).update();
        if (count != 1) {
            throw new TaskConflict("任务已离开队首。");
        }
    }

    /** 将仍在执行的 task 标为明确失败，保存分类 kind 和公开原因 reason 并放行下一项。 */
    @Transactional
    public void Fail(TaskRecord task, String kind, String reason) {
        if (IsHead(task.sessionId(), task.taskId()) && jdbc.sql("""
                UPDATE agent_task SET status='FAILED', failure_kind=?, error_message=? WHERE task_id=? AND status='RUNNING'
                """).params(kind, reason, task.taskId()).update() == 1) {
            Advance(task);
            jdbc.sql("""
                    UPDATE agent_task_step SET status='FAILED',finished_at=CURRENT_TIMESTAMP(6)
                    WHERE task_id=? AND status='RUNNING'
                    """).param(task.taskId()).update();
        }
    }

    /** 返回 session 中序号严格大于 after 的至多 limit 项，包含没有问答的任务。 */
    public java.util.List<TaskRecord> History(String session, long after, int limit) {
        if (after < 0 || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("分页范围无效。");
        }
        return jdbc.sql(selectTask + " WHERE session_id=? AND sequence_no>? ORDER BY sequence_no LIMIT ?")
                .params(session, after, limit).query(TaskRecord.class).list();
    }

    /** 取消尚未启动的 taskId。队首取消时在同一事务中选取下一项。 */
    @Transactional
    public TaskRecord Cancel(String taskId) {
        TaskRecord task = Get(taskId);
        boolean head = IsHead(task.sessionId(), taskId);
        int changed = jdbc.sql("""
                UPDATE agent_task SET status='CANCELLED'
                WHERE task_id=? AND status='PENDING' AND started=FALSE
                """).param(taskId).update();
        if (changed != 1) {
            throw new TaskConflict("只能取消首次执行前的排队任务。");
        }
        if (head) {
            Advance(task);
        }
        return Get(taskId);
    }

    /** 结束 task 当前不可用的模型回复 failure，保留已知用量、未知费用和原执行位置。 */
    @Transactional
    public void RejectModel(TaskRecord task, com.xq.miniagent.model.RejectedModelReply failure) {
        if (!IsHead(task.sessionId(), task.taskId())) {
            throw new TaskConflict("任务已离开队首。");
        }
        int changed = jdbc.sql("""
                UPDATE agent_task_step SET input_tokens=?,output_tokens=?,estimated=FALSE,
                    unconfirmed_cost=?,status='FAILED',finished_at=CURRENT_TIMESTAMP(6)
                WHERE task_id=? AND step_type='MODEL' AND status='RUNNING'
                """).params(failure.Input(), failure.Output(), failure.UnconfirmedCost(), task.taskId()).update();
        if (changed != 1) {
            throw new TaskConflict("当前模型尝试已结束。");
        }
        jdbc.sql("""
                UPDATE agent_task SET unconfirmed_cost=unconfirmed_cost OR ?,
                    checkpoint_json=IF(?,JSON_SET(checkpoint_json,'$.unconfirmedCost',CAST('true' AS JSON)),checkpoint_json),
                    result_json=(SELECT JSON_OBJECT('inputTokens',SUM(input_tokens),'outputTokens',SUM(output_tokens))
                                 FROM agent_task_step WHERE task_id=?)
                WHERE task_id=? AND status='RUNNING'
                """).params(failure.UnconfirmedCost(), failure.UnconfirmedCost(), task.taskId(), task.taskId()).update();
        Fail(task, "UPSTREAM", "模型回复不可用。");
    }
}
