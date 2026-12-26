package com.xq.miniagent.task;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 一次同步 HTTP 等待。等待截止时只中断查询，执行线程独立运行。 */
public final class TaskWaiter implements Callable<TaskRecord> {
    private final TaskRepository tasks;
    private final String caller;
    private volatile TaskRecord latest;

    /** 从受理事务返回的 initial 开始，使用 tasks 按 caller 的权限查询状态。 */
    public TaskWaiter(TaskRepository tasks, TaskRecord initial, String caller) {
        this.tasks = tasks;
        this.caller = caller;
        latest = initial;
    }

    /** 最多等待 waitMillis 毫秒，避免连接池等待或慢查询阻塞响应。 */
    public TaskRecord Await(long waitMillis) {
        if (waitMillis <= 0 || latest.Terminal() || "UNKNOWN".equals(latest.status())) {
            return latest;
        }
        FutureTask<TaskRecord> poll = new FutureTask<>(this);
        Thread.startVirtualThread(poll);
        try {
            return poll.get(waitMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            return latest;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return latest;
        } catch (ExecutionException exception) {
            throw new IllegalStateException("查询任务状态失败。", exception.getCause());
        } finally {
            poll.cancel(true);
        }
    }

    /** 返回终态或待核实状态，超时响应只使用在等待期间已取得的进度。 */
    @Override
    public TaskRecord call() throws InterruptedException {
        // 两次查询之间不持有数据库连接，只有本次请求继续等待时才会再次查询。
        while (!Thread.currentThread().isInterrupted()) {
            Thread.sleep(50);
            TaskRecord current = tasks.GetOwned(latest.taskId(), caller);
            if (current.Terminal() || "UNKNOWN".equals(current.status())) {
                return current;
            }
            latest = current;
        }
        return latest;
    }
}
