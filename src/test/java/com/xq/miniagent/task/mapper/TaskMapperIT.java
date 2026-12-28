package com.xq.miniagent.task.mapper;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.convert.TaskPersistenceConverter;
import com.xq.miniagent.task.entity.TaskEntity;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 通过专用 MySQL 库验证领取时的锁范围，以及中断重试的时间精度与条件更新。 */
@EnabledIfEnvironmentVariable(named = "AGENT_TEST_DB_URL",
        matches = "jdbc:mysql://[a-zA-Z0-9.-]+(?::[0-9]+)?/mini_agent_harness_test\\w*")
@SpringBootTest(properties = {"spring.datasource.url=${AGENT_TEST_DB_URL}", "agent.scheduling=false"})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
class TaskMapperIT {

    private static final int ER_LOCK_NOWAIT = 3572;

    private final PlatformTransactionManager transactionManager;
    private final JdbcTemplate jdbc;
    private final TaskMapper tasks;
    private final SessionOwnerMapper owners;
    private final TaskPersistenceConverter converter;
    private final ObjectMapper json;
    private final String sessionId = "lock-" + UUID.randomUUID();
    private final String taskId = UUID.randomUUID().toString();

    /** 提前提交测试行，让两个独立事务都能读到相同的归属和任务。 */
    @BeforeEach
    void insertFixture() {
        owners.ensureRow(sessionId);
        owners.bindOwner(sessionId, "tester");
        String request = json.writeValueAsString(new AgentRequest(sessionId, "检查锁", null));
        TaskEntity task = converter.toPendingTask(taskId, UUID.randomUUID().toString(), sessionId, 1, null, request);
        task.setStatus("RUNNING");
        task.setStarted(true);
        tasks.insert(task);
    }

    @AfterEach
    void removeFixture() {
        tasks.deleteById(taskId);
        owners.deleteById(sessionId);
    }

    @Test
    @DisplayName("领取前只共享锁定归属行，其他事务可以读归属、锁任务，不能改归属")
    void takesSharedLockOnlyOnOwner() {
        TransactionTemplate claimant = new TransactionTemplate(transactionManager);
        TransactionTemplate competitor = new TransactionTemplate(transactionManager);
        competitor.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        competitor.setTimeout(5);

        claimant.executeWithoutResult(outer -> {
            assertNull(tasks.lockEligibleSession(taskId, Set.of()));
            assertEquals(sessionId, tasks.lockEligibleSession(taskId, Set.of("tester")));
            // 另取连接立即探测锁，无需轮询或等待锁超时。
            competitor.executeWithoutResult(inner -> {
                assertEquals(taskId, jdbc.queryForObject("SELECT task_id FROM agent_task "
                        + "WHERE task_id = ? FOR UPDATE NOWAIT", String.class, taskId));
                String query = "SELECT owner_id FROM agent_session_owner WHERE session_id = ? ";
                assertEquals("tester", jdbc.queryForObject(query + "FOR SHARE NOWAIT", String.class, sessionId));
                DataAccessException failure = assertThrows(DataAccessException.class,
                        () -> jdbc.queryForObject(query + "FOR UPDATE NOWAIT", String.class, sessionId));
                SQLException cause = assertInstanceOf(SQLException.class, failure.getMostSpecificCause());
                assertEquals(ER_LOCK_NOWAIT, cause.getErrorCode());
            });
        });
    }

    @Test
    @DisplayName("中断重试从原尝试时间跨秒累加微秒，重复提交不增加重试计数")
    void retriesOnlyOnceFromOriginalStart() {
        LocalDateTime start = LocalDateTime.of(2025, 12, 31, 23, 59, 59, 999_999_000);
        TaskRetryUpdate update = new TaskRetryUpdate(taskId, "PENDING", false, false, 1, 2_000, start, null, null);

        assertEquals(1, tasks.applyRetry(update));
        assertEquals(0, tasks.applyRetry(update));

        TaskRecord task = tasks.getTask(taskId);
        assertEquals(LocalDateTime.of(2026, 1, 1, 0, 0, 0, 1_999_000), task.nextRetryAt());
        assertEquals(1, task.retryCount());
        assertEquals("PENDING", task.status());
    }
}
