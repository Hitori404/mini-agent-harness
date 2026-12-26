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
            SELECT task_id, session_id, sequence_no, status, phase, request_json, result_json, error_message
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

    /** 在 request 的会话内按 key 判重，原子写入内容、受理序号和队首。空键表示每次受理。 */
    @Transactional
    public TaskRecord Submit(AgentRequest request, String key) {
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
                INSERT INTO agent_task(task_id,session_id,sequence_no,idempotency_key,request_json,status)
                VALUES(?,?,?,?,?,'PENDING')
                """).params(taskId, session, sequence, key, mapper.writeValueAsString(request)).update();
        jdbc.sql("""
                UPDATE agent_session_queue SET next_sequence=next_sequence+1,
                    head_task_id=COALESCE(head_task_id,?) WHERE session_id=?
                """).params(taskId, session).update();
        return Get(taskId);
    }
}
