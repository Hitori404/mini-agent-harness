package com.xq.miniagent.common.logging;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证请求、任务和线程池之间的诊断上下文隔离。 */
class TraceContextTest {

    @AfterEach
    void cleanUp() {
        MDC.clear();
    }

    @Test
    @DisplayName("任务嵌套失败后逐层恢复调用方上下文")
    void restoresNestedContextAfterFailure() {
        MDC.put("tenant", "outer");
        try (TraceContext request = TraceContext.forTask("request", null)) {
            assertThrows(IllegalStateException.class, () -> {
                try (TraceContext task = TraceContext.forTask("submission", "task-1")) {
                    assertEquals("submission", TraceContext.traceId());
                    assertEquals("task-1", MDC.get("taskId"));
                    MDC.put("temporary", "value");
                    throw new IllegalStateException();
                }
            });
            assertEquals(Map.of("tenant", "outer", "traceId", "request"), MDC.getCopyOfContextMap());
        }
        assertEquals(Map.of("tenant", "outer"), MDC.getCopyOfContextMap());
    }

    @Test
    @DisplayName("异步任务读取提交时快照，异常后复用线程保留原上下文")
    void restoresReusedWorkerOnException() throws Exception {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            executor.submit(() -> MDC.put("worker", "original")).get(5, TimeUnit.SECONDS);
            MDC.put("traceId", "at-submit");
            Runnable work = TraceContext.wrap(() -> {
                assertEquals(Map.of("traceId", "at-submit"), MDC.getCopyOfContextMap());
                MDC.put("taskId", "temp");
                throw new IllegalArgumentException();
            });
            MDC.put("traceId", "changed");
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> executor.submit(work).get(5, TimeUnit.SECONDS));
            assertEquals(IllegalArgumentException.class, failure.getCause().getClass());
            assertEquals(Map.of("worker", "original"),
                    executor.submit(MDC::getCopyOfContextMap).get(5, TimeUnit.SECONDS));
            assertEquals("changed", TraceContext.traceId());
        }
    }

    @Test
    @DisplayName("提交方和工作线程没有上下文时不会留下任务字段")
    void clearsEmptyContext() {
        MDC.clear();
        Runnable noContext = TraceContext.wrap(() -> {
            assertNull(MDC.get("traceId"));
            MDC.put("taskId", "temporary");
        });
        noContext.run();
        assertNull(MDC.get("taskId"));
        try (TraceContext ignored = TraceContext.forTask("invalid\nvalue", "untrusted\tvalue")) {
            assertTrue(TraceContext.traceId().matches("[a-f0-9-]{36}"));
            assertNull(MDC.get("taskId"));
        }
        assertNull(MDC.get("traceId"));
    }
}
