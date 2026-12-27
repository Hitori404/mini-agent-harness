package com.xq.miniagent.task;

import com.xq.miniagent.CallerCredentials;
import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.tool.ExampleRunResourceProvider;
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
    private final ExampleRunResourceProvider resources;
    private final java.util.Set<String> activeOwners;
    private static final String ownedBy = """
             AND EXISTS (SELECT 1 FROM agent_session_owner o
                         WHERE o.session_id=agent_task.session_id AND o.owner_id=?)
            """;

    /** 用 jdbc 读写队列，mapper 转换请求与结果，由 resources 检查已有目录，credentials 限定可调度的调用者。 */
    public TaskRepository(JdbcClient jdbc, ObjectMapper mapper, ExampleRunResourceProvider resources,
                          CallerCredentials credentials) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.resources = resources;
        activeOwners = credentials.ActiveOwners();
    }

    /** 根据 taskId 查询一项任务，未知编号时报告不存在。 */
    TaskRecord Get(String taskId) {
        return jdbc.sql(selectTask + " WHERE task_id=?").param(taskId).query(TaskRecord.class)
                .optional().orElseThrow();
    }

    /** 在读取 taskId 的请求及结果前限制所属 caller，未授权与不存在返回同一错误。 */
    public TaskRecord GetOwned(String taskId, String caller) {
        return jdbc.sql(selectTask + " WHERE task_id=?" + ownedBy).params(taskId, caller)
                .query(TaskRecord.class).optional().orElseThrow();
    }

    /** 在受理事务内串行核对 session 对应的 caller，只有全新会话允许首次绑定。 */
    private void BindOwner(String session, String caller) {
        jdbc.sql("""
                INSERT INTO agent_session_owner(session_id) VALUES (?)
                ON DUPLICATE KEY UPDATE session_id=session_id
                """).param(session).update();
        String owner = jdbc.sql("""
                SELECT COALESCE(owner_id,'') FROM agent_session_owner WHERE session_id=? FOR UPDATE
                """).param(session).query(String.class).single();
        if (!owner.isEmpty()) {
            if (!owner.equals(caller)) {
                throw new java.util.NoSuchElementException();
            }
            return;
        }
        boolean existing = jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM agent_session WHERE session_id=?)
                    OR EXISTS(SELECT 1 FROM agent_session_queue WHERE session_id=?)
                    OR EXISTS(SELECT 1 FROM agent_task WHERE session_id=?)
                """).params(session, session, session).query(Boolean.class).single();
        if (existing || resources.HasSessionDirectory(session)) {
            throw new java.util.NoSuchElementException();
        }
        jdbc.sql("UPDATE agent_session_owner SET owner_id=? WHERE session_id=?").params(caller, session).update();
    }

    /** 先核对 caller，再在 request 的会话内按 key 判重，原子写入首次请求 traceId、内容、受理序号和队首。 */
    @Transactional
    public TaskRecord Submit(AgentRequest request, String key, String traceId, String caller) {
        request.Validate();
        if (key != null && !key.matches("[!-~]{1,128}")) {
            throw new IllegalArgumentException("幂等键必须为 1 至 128 个可见 ASCII 字符。");
        }
        String session = request.sessionId();
        BindOwner(session, caller);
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

    /** 只恢复归属已经核实、调用者仍然有效的中断任务。 */
    public java.util.List<String> InterruptedTasks() {
        if (activeOwners.isEmpty()) {
            return java.util.List.of();
        }
        return jdbc.sql("""
                SELECT t.task_id FROM agent_task t JOIN agent_session_owner o ON o.session_id=t.session_id
                WHERE t.status='RUNNING' AND o.owner_id IN (:owners)
                """).param("owners", activeOwners).query(String.class).list();
    }

    /** 只扫描有效调用者的到期队首，旧库未分配的任务保留原位。 */
    public java.util.List<String> Due() {
        if (activeOwners.isEmpty()) {
            return java.util.List.of();
        }
        return jdbc.sql("""
                SELECT t.task_id FROM agent_task t JOIN agent_session_queue q ON q.head_task_id=t.task_id
                JOIN agent_session_owner o ON o.session_id=t.session_id
                WHERE t.status='PENDING' AND t.next_retry_at<=CURRENT_TIMESTAMP(6) AND o.owner_id IN (:owners)
                ORDER BY t.next_retry_at LIMIT 32
                """).param("owners", activeOwners).query(String.class).list();
    }

    /** 仅在 taskId 仍是到期队首时启动并返回任务，竞争失败返回 null。 */
    @Transactional
    public TaskRecord Claim(String taskId) {
        if (activeOwners.isEmpty()) {
            return null;
        }
        String session = jdbc.sql("""
                SELECT t.session_id FROM agent_task t JOIN agent_session_owner o ON o.session_id=t.session_id
                WHERE t.task_id=:task AND o.owner_id IN (:owners) FOR SHARE OF o
                """).param("task", taskId).param("owners", activeOwners).query(String.class).optional().orElse(null);
        if (session == null || !IsHead(session, taskId)) {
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

    /** 返回 caller 的 session 中序号严格大于 after 的至多 limit 项，包含没有问答的任务。 */
    public java.util.List<TaskRecord> History(String session, long after, int limit, String caller) {
        if (after < 0 || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("分页范围无效。");
        }
        return jdbc.sql(selectTask + " WHERE session_id=? AND sequence_no>?" + ownedBy + " ORDER BY sequence_no LIMIT ?")
                .params(session, after, caller, limit).query(TaskRecord.class).list();
    }

    /** 取消 caller 名下尚未启动的 taskId。队首取消时在同一事务中选取下一项。 */
    @Transactional
    public TaskRecord Cancel(String taskId, String caller) {
        TaskRecord task = GetOwned(taskId, caller);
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
                UPDATE agent_task_step SET input_tokens=?,output_tokens=?,estimated=?,
                    unconfirmed_cost=?,status='FAILED',finished_at=CURRENT_TIMESTAMP(6)
                WHERE task_id=? AND step_type='MODEL' AND status='RUNNING'
                """).params(failure.Input(), failure.Output(), failure.Estimated(),
                failure.UnconfirmedCost(), task.taskId()).update();
        if (changed != 1) {
            throw new TaskConflict("当前模型尝试已结束。");
        }
        jdbc.sql("""
                UPDATE agent_task SET unconfirmed_cost=unconfirmed_cost OR ?,
                    checkpoint_json=IF(?,JSON_SET(checkpoint_json,'$.unconfirmedCost',CAST('true' AS JSON)),checkpoint_json),
                    result_json=(SELECT JSON_OBJECT('inputTokens',SUM(input_tokens),'outputTokens',SUM(output_tokens),
                                     'estimated',CAST(IF(MAX(estimated),'true','false') AS JSON))
                                 FROM agent_task_step WHERE task_id=?)
                WHERE task_id=? AND status='RUNNING'
                """).params(failure.UnconfirmedCost(), failure.UnconfirmedCost(), task.taskId(), task.taskId()).update();
        if (failure.RejectedByCheckpoint()) {
            Fail(task, "INVALID", "任务参数或技能无效。");
        } else {
            Fail(task, "UPSTREAM", "模型回复不可用。");
        }
    }
}
