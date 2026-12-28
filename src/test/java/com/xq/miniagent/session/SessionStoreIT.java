package com.xq.miniagent.session;

import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 在显式配置的专用 MySQL 库内验证真实会话存储，不启动调度或访问模型。 */
@EnabledIfEnvironmentVariable(named = "AGENT_TEST_DB_URL",
        matches = "jdbc:mysql://[a-zA-Z0-9.-]+(?::[0-9]+)?/mini_agent_harness_test\\w*")
@SpringBootTest(properties = {"spring.datasource.url=${AGENT_TEST_DB_URL}", "agent.scheduling=false"})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
class SessionStoreIT {

    private final SessionStore sessions;
    private final JdbcTemplate jdbc;
    private final String sessionId = "Study-" + UUID.randomUUID();
    private final String otherId = "s" + sessionId.substring(1);
    private final SessionMemory memory = new SessionMemory("会话摘要", "长期记忆", 0);

    /** 各次保存使用真实事务，仅清理本例随机生成的两个会话，先删除有外键的问答。 */
    @AfterEach
    void removeTestSessions() {
        jdbc.update("DELETE FROM agent_turn WHERE session_id IN (?, ?)", sessionId, otherId);
        jdbc.update("DELETE FROM agent_session WHERE session_id IN (?, ?)", sessionId, otherId);
    }

    @Test
    @DisplayName("大小写不同的会话互不干扰，压缩游标只返回后续问答并按自增主键升序排列")
    void loadsOnlyLaterTurnsInTheSameSession() {
        assertEquals(new SessionMemory("", "", 0), sessions.LoadMemory(sessionId));
        CompletedTurn first = turn("第一轮", null);
        sessions.Save(sessionId, memory, first);
        long cursor = turnId(first);
        sessions.Save(otherId, memory, turn("另一会话", null));
        SessionMemory compressed = new SessionMemory("压缩后", "长期记忆", cursor);
        CompletedTurn second = turn("第二轮", null);
        CompletedTurn third = turn("第三轮", null);
        sessions.Save(sessionId, compressed, second);
        sessions.Save(sessionId, compressed, third);

        List<ConversationTurn> recent = sessions.LoadRecent(sessionId, cursor);

        long secondId = turnId(second);
        long thirdId = turnId(third);
        assertTrue(cursor > 0 && cursor < secondId && secondId < thirdId);
        assertEquals(List.of(new ConversationTurn(secondId, second.question(), second.answer()),
                new ConversationTurn(thirdId, third.question(), third.answer())), recent);
        assertTrue(sessions.LoadRecent(sessionId, thirdId).isEmpty());
        assertEquals(compressed, sessions.LoadMemory(sessionId));
        assertEquals(memory, sessions.LoadMemory(otherId));
    }

    @Test
    @DisplayName("问答保留十四位小数费用、大整数用量和换行步骤，未定价时写入 SQL NULL")
    void keepsExactCostAndNullDistinct() {
        CompletedTurn priced = turn("已配置单价", new BigDecimal("123456789012345678.12345678901234"));
        CompletedTurn unpriced = turn("未配置单价", null);

        sessions.Save(sessionId, memory, priced);
        sessions.Save(sessionId, memory, unpriced);

        String costQuery = "SELECT cost FROM agent_turn WHERE trace_id = ?";
        assertEquals(priced.cost(), jdbc.queryForObject(costQuery, BigDecimal.class, priced.traceId()));
        assertNull(jdbc.queryForObject(costQuery, BigDecimal.class, unpriced.traceId()));
        assertEquals(priced.inputTokens(), jdbc.queryForObject(
                "SELECT input_tokens FROM agent_turn WHERE trace_id = ?", Long.class, priced.traceId()));
        assertEquals("调用模型\n调用工具", jdbc.queryForObject(
                "SELECT steps FROM agent_turn WHERE trace_id = ?", String.class, priced.traceId()));
    }

    @Test
    @DisplayName("重复追踪编号导致问答插入失败时，记忆与压缩游标一起回滚")
    void rollsBackMemoryWhenTraceAlreadyExists() {
        CompletedTurn first = turn("仅提交一次", null);
        sessions.Save(sessionId, memory, first);
        long firstId = turnId(first);
        SessionMemory changed = new SessionMemory("不应生效", "旧记忆不能被覆盖", firstId);

        assertThrows(DuplicateKeyException.class, () -> sessions.Save(sessionId, changed, first));

        assertEquals(memory, sessions.LoadMemory(sessionId));
        assertEquals(List.of(new ConversationTurn(firstId, first.question(), first.answer())),
                sessions.LoadRecent(sessionId, 0));
    }

    /** 通过独立查询核实数据库实际分配的主键，避免用待测读路径生成断言。 */
    private long turnId(CompletedTurn turn) {
        return jdbc.queryForObject("SELECT turn_id FROM agent_turn WHERE trace_id = ?", Long.class, turn.traceId());
    }

    private CompletedTurn turn(String question, BigDecimal cost) {
        return new CompletedTurn(UUID.randomUUID().toString(), question, "回答：" + question,
                List.of("调用模型", "调用工具"), 4_294_967_300L, 7L, true, cost);
    }
}
