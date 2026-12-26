package com.xq.miniagent.example.session;

import com.xq.miniagent.core.session.CompletedTurn;
import com.xq.miniagent.core.session.ConversationTurn;
import com.xq.miniagent.core.session.SessionMemory;
import com.xq.miniagent.core.session.SessionStore;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 从数据库恢复指定会话，在任务成功后一起保存记忆、回答和用量。
 */
@Repository
public class JdbcSessionStore implements SessionStore {

    private final JdbcClient jdbcClient;

    /**
     * 创建会话存储。
     *
     * @param jdbcClient 连接应用数据库的 SQL 客户端
     */
    public JdbcSessionStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 查询已保存的记忆。
     *
     * @param sessionId 会话标识
     * @return 已保存的记忆，新会话返回空记忆
     */
    @Override
    public SessionMemory LoadMemory(String sessionId) {
        return jdbcClient.sql("""
                SELECT summary, long_memory, compressed_through
                FROM agent_session WHERE session_id = ?
                """)
                .param(sessionId)
                .query(SessionMemory.class)
                .optional()
                .orElse(new SessionMemory("", "", 0));
    }

    /**
     * 按时间顺序读取尚未压缩的完整对话。
     *
     * @param sessionId 会话标识
     * @param compressedThrough 已进入摘要的最后一轮问答序号
     * @return 当前会话的近期问答
     */
    @Override
    public List<ConversationTurn> LoadRecent(String sessionId, long compressedThrough) {
        return jdbcClient.sql("""
                SELECT turn_id, question, answer FROM agent_turn
                WHERE session_id = ? AND turn_id > ? ORDER BY turn_id
                """)
                .params(sessionId, compressedThrough)
                .query(ConversationTurn.class)
                .list();
    }

    /**
     * 在同一事务内保存记忆和问答，任一步失败时一起回滚。
     * @param sessionId 当前会话标识
     * @param sessionMemory 更新后的记忆
     * @param completedTurn 本轮问答与统计
     */
    @Override
    @Transactional
    public void Save(String sessionId, SessionMemory sessionMemory, CompletedTurn completedTurn) {
        jdbcClient.sql("""
                INSERT INTO agent_session (session_id, summary, long_memory, compressed_through)
                VALUES (?, ?, ?, ?) AS incoming
                ON DUPLICATE KEY UPDATE summary = incoming.summary, long_memory = incoming.long_memory,
                                        compressed_through = incoming.compressed_through
                """)
                .params(sessionId, sessionMemory.summary(), sessionMemory.longMemory(),
                        sessionMemory.compressedThrough())
                .update();
        jdbcClient.sql("""
                INSERT INTO agent_turn (session_id, trace_id, question, answer, steps,
                                        input_tokens, output_tokens, estimated, cost)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(sessionId, completedTurn.traceId(), completedTurn.question(),
                        completedTurn.answer(), String.join("\n", completedTurn.steps()), completedTurn.inputTokens(),
                        completedTurn.outputTokens(), completedTurn.estimated(), completedTurn.cost())
                .update();
    }
}
