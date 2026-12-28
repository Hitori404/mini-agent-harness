package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** 验证同步等待只管理轮询线程，不改变后台任务及调用线程的状态。 */
@Timeout(8)
class TaskWaiterTest {

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED", "FAILED", "SUCCEEDED", "UNKNOWN"})
    @DisplayName("任务已结束或等待人工核实时直接返回初始状态")
    void doesNotPollFinishedOrUnknownTasks(String status) {
        TaskRecord initial = task(status);
        assertSame(initial, new TaskWaiter(1000).await(initial, () -> fail("不应查询数据库")));
    }

    @Test
    @DisplayName("不等待时不启动查询")
    void supportsImmediateResponse() {
        TaskRecord initial = task("PENDING");
        assertSame(initial, new TaskWaiter(0).await(initial, () -> fail("不应启动轮询")));
    }

    @Test
    @DisplayName("轮询携带请求上下文，查询失败保留原因且不影响调用方")
    void propagatesTraceAndFailure() {
        RuntimeException cause = new RuntimeException("模拟数据库异常");
        try (TraceContext ignored = TraceContext.forTask("request", "task")) {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> new TaskWaiter(3000).await(task("RUNNING"), () -> {
                        assertEquals("request", TraceContext.traceId());
                        assertEquals("task", MDC.get("taskId"));
                        MDC.clear();
                        throw cause;
                    }));
            assertSame(cause, failure.getCause());
            assertEquals("request", TraceContext.traceId());
        }
    }

    @Test
    @DisplayName("中断调用线程只停止慢查询并返回最近状态，保留中断标志")
    void stopsBlockedQueryOnInterruption() throws InterruptedException {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskRecord initial = task("PENDING");
        TaskRecord running = task("RUNNING");
        AtomicBoolean first = new AtomicBoolean(true);
        AtomicBoolean flag = new AtomicBoolean();
        AtomicReference<TaskRecord> response = new AtomicReference<>();
        Thread caller = Thread.startVirtualThread(() -> {
            response.set(new TaskWaiter(6000).await(initial, () -> {
                if (first.getAndSet(false)) {
                    return running;
                }
                blocked.countDown();
                try {
                    release.await();
                } catch (InterruptedException exception) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                }
                return task("SUCCEEDED");
            }));
            flag.set(Thread.currentThread().isInterrupted());
        });
        try {
            assertTrue(blocked.await(3, TimeUnit.SECONDS));
            caller.interrupt();
            caller.join(2000);
            assertTrue(flag.get());
            assertSame(running, response.get());
            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            caller.interrupt();
        }
    }

    private TaskRecord task(String status) {
        return new TaskRecord("task", "trace", "office", 1, status, "PREPARE", "{}",
                null, null, null, false, 0, null);
    }
}
