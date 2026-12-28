package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** 只控制同步响应的等待时间。即使连接池或查询阻塞，也不占用提交事务或取消后台执行。 */
@Component
class TaskWaiter {
    private static final long POLL_INTERVAL_MILLIS = 50;

    private final long waitMillis;

    TaskWaiter(@Value("${agent.wait-ms:120000}") long waitMillis) {
        this.waitMillis = waitMillis;
    }

    /** 每个调用单独保存最新状态，超时和中断都只终止本次轮询。 */
    TaskRecord await(TaskRecord initial, Supplier<TaskRecord> query) {
        if (waitMillis <= 0 || initial.canStopWaiting()) {
            return initial;
        }
        AtomicReference<TaskRecord> latest = new AtomicReference<>(initial);
        CountDownLatch stop = new CountDownLatch(1);
        FutureTask<TaskRecord> poll = new FutureTask<>(() -> pollUntilStopped(query, latest, stop));
        Thread.startVirtualThread(TraceContext.wrap(poll));
        try {
            return poll.get(waitMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            return latest.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return latest.get();
        } catch (ExecutionException exception) {
            throw new IllegalStateException("查询任务状态失败。", exception.getCause());
        } finally {
            stop.countDown();
            poll.cancel(true);
        }
    }

    /** 在两次查询之间等待可取消的间隔，不持有连接。终态仅在截止时间内完成的查询中返回。 */
    private TaskRecord pollUntilStopped(Supplier<TaskRecord> query, AtomicReference<TaskRecord> latest,
                                        CountDownLatch stop) throws InterruptedException {
        while (!stop.await(POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS)) {
            TaskRecord current = query.get();
            if (current.canStopWaiting()) {
                return current;
            }
            latest.set(current);
        }
        return latest.get();
    }
}
