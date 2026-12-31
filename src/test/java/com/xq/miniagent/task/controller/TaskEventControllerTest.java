package com.xq.miniagent.task.controller;

import com.xq.miniagent.task.TaskProgressSettings;
import jakarta.servlet.ServletOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 在 Servlet 可写通知边界模拟网络背压，不依赖操作系统套接字缓冲区的具体大小。 */
class TaskEventControllerTest {

    @Test
    @Timeout(12)
    @DisplayName("慢连接五秒仍不可写时终止发送，另一条连接可以独立刷新")
    void isolatesSlowSubscriber() throws Exception {
        ServletOutputStream blocked = mock(ServletOutputStream.class);
        CountDownLatch waiting = new CountDownLatch(1);
        when(blocked.isReady()).thenAnswer(call -> {
            waiting.countDown();
            return false;
        });
        ServletOutputStream ready = mock(ServletOutputStream.class);
        when(ready.isReady()).thenReturn(true);
        TaskEventController.Connection slow = new TaskEventController.Connection(blocked);
        TaskEventController.Connection fast = new TaskEventController.Connection(ready);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<IOException> timeout = pool.submit(() -> assertThrows(IOException.class, () -> slow.write("需回放")));
            assertTrue(waiting.await(2, TimeUnit.SECONDS));
            fast.write("已送达");
            verify(ready).flush();
            assertFalse(timeout.isDone());
            assertTrue(timeout.get(7, TimeUnit.SECONDS).getMessage().contains("超时"));
            verify(blocked, never()).flush();
        }
    }

    @Test
    @DisplayName("拒绝会使定时扫描或心跳失效的非正时限")
    void rejectsInvalidDurations() {
        assertThrows(IllegalArgumentException.class,
                () -> new TaskProgressSettings(true, Duration.ZERO, Duration.ofSeconds(15)));
        assertThrows(IllegalArgumentException.class,
                () -> new TaskProgressSettings(false, Duration.ofMinutes(30), Duration.ofSeconds(-1)));
    }
}
