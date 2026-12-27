package com.xq.miniagent.task;

import com.xq.miniagent.CallerCredentials;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.model.RejectedModelReply;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** 为每次外部调用保存独立的尝试记录，与任务最新检查点在同一短事务内更新。 */
@Service
public class StepJournal {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;
    private final int maxBytes;
    private final List<String> secrets;
    private final CallerCredentials credentials;

    /** 绑定 jdbc、mapper、快照上限 maxBytes、个人凭据 credentials 和旧密钥 caller、管理 admin、模型 model、数据库 db 凭据。 */
    public StepJournal(JdbcClient jdbc, ObjectMapper mapper, CallerCredentials credentials,
                       @Value("${agent.checkpoint-bytes:4194304}") int maxBytes,
                       @Value("${agent.api-key}") String caller, @Value("${agent.admin-key}") String admin,
                       @Value("${agent.model.api-key}") String model, @Value("${spring.datasource.password}") String db) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.credentials = credentials;
        this.maxBytes = maxBytes;
        secrets = List.of(caller, admin, model, db);
    }

    /** 取回 taskId 最新一次提交的可恢复状态，首次执行返回空。 */
    public RunState Load(String taskId) {
        return Read(taskId, "");
    }

    /** 查询 taskId 的检查点，lock 只用于内部指定加锁读取。 */
    private RunState Read(String taskId, String lock) {
        String json = jdbc.sql("SELECT COALESCE(checkpoint_json,'') FROM agent_task WHERE task_id=?" + lock)
                .param(taskId).query(String.class).single();
        return json.isEmpty() ? null : mapper.readValue(json, RunState.class);
    }

    /** 查询 taskId 按步骤和尝试排序的公开信息。 */
    public List<StepView> Steps(String taskId) {
        return jdbc.sql("""
                SELECT step_no, attempt_no, round_no, step_type, operation_id, call_id, status,
                       input_tokens, output_tokens, estimated, unconfirmed_cost, started_at, finished_at, decision, resolved_at
                FROM agent_task_step WHERE task_id=? ORDER BY step_no, attempt_no
                """).param(taskId).query(StepView.class).list();
    }

    /** 序列化 state，不能保存完整现场或包含服务凭据时拒绝继续执行。 */
    public String Encode(RunState state) {
        String json = mapper.writeValueAsString(state);
        if (json.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new IllegalArgumentException("执行现场超出大小限制。");
        }
        CheckContent(json);
        return json;
    }

    /** 检查快照或核实说明 text，避免服务回显的连接凭据和认证头进入存储。 */
    public void CheckContent(String text) {
        credentials.CheckContent(text, mapper, secrets);
        if (text.matches("(?is).*(?:authorization|x-api-key|api-key|mcp-session-id)[\\\\\"'\\s]*[:=].*")) {
            throw new IllegalArgumentException("执行现场含有认证头。");
        }
    }

    /** 锁定任务行，将 state 与原步骤核对，原子提交尝试记录和下一位置。 */
    @Transactional
    public void Save(RunState state) {
        String json;
        try {
            json = Encode(state);
        } catch (IllegalArgumentException exception) {
            // 工具调用后也保留上一条模型回复，只有刚收到的模型回复需要结算。
            if (!state.started() && state.toolResult() == null && state.reply() != null) {
                throw new RejectedModelReply(state.reply());
            }
            throw exception;
        }
        RunState previous = Read(state.taskId(), " FOR UPDATE");
        if (state.started()) {
            int step = previous == null ? 1 : previous.step();
            int attempt = previous == null ? 0 : previous.attempt();
            if (state.step() != step || state.attempt() != attempt + 1
                    || (previous != null && previous.phase() != state.phase())) {
                throw new TaskConflict("任务执行位置已改变。");
            }
            Begin(state);
        } else {
            if (previous == null || !previous.started() || previous.step() + 1 != state.step()) {
                throw new TaskConflict("当前步骤未登记。");
            }
            Finish(previous, state);
        }
        int count = jdbc.sql("""
                UPDATE agent_task SET checkpoint_json=?,phase=? WHERE task_id=? AND status='RUNNING'
                """).params(json, state.phase().name(), state.taskId()).update();
        if (count != 1) {
            throw new TaskConflict("任务不在执行中。");
        }
    }

    /** 保存 state 的原始调用内容与尝试编号。 */
    private void Begin(RunState state) {
        boolean model = state.phase() == RunState.Phase.CALL_MODEL;
        Object request = model ? Map.of("messages", state.input(), "tools", state.AvailableTools()) : state.Call();
        jdbc.sql("""
                INSERT INTO agent_task_step(task_id,round_no,step_type,step_no,attempt_no,operation_id,
                                            call_id,status,request_json)
                VALUES(?,?,?,?,?,?,?,'RUNNING',?)
                """).params(state.taskId(), state.round(), model ? "MODEL" : "TOOL", state.step(), state.attempt(),
                state.operationId(), model ? null : state.Call().id(), mapper.writeValueAsString(request)).update();
    }

    /** 将 after 的结果和用量写回 before 对应的唯一尝试。 */
    private void Finish(RunState before, RunState after) {
        ModelReply reply = before.phase() == RunState.Phase.CALL_MODEL ? after.reply() : null;
        String status = reply == null && !after.toolResult().success() ? "TOOL_ERROR" : "SUCCEEDED";
        int count = jdbc.sql("""
                UPDATE agent_task_step SET status=?,result_json=?,input_tokens=?,output_tokens=?,estimated=?,
                    finished_at=CURRENT_TIMESTAMP(6)
                WHERE task_id=? AND step_no=? AND attempt_no=? AND status='RUNNING'
                """).params(status, mapper.writeValueAsString(reply == null ? after.toolResult() : reply),
                        reply == null ? null : reply.inputTokens(), reply == null ? null : reply.outputTokens(),
                        reply == null ? null : reply.estimated(), before.taskId(), before.step(), before.attempt()).update();
        if (count != 1) {
            throw new TaskConflict("当前步骤尝试已结束。");
        }
    }
}
