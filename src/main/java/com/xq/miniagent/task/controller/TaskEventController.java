package com.xq.miniagent.task.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskProgressSettings;
import com.xq.miniagent.task.AnswerHub;
import com.xq.miniagent.task.service.TaskService;
import com.xq.miniagent.task.service.TaskEventService;
import com.xq.miniagent.task.vo.TaskEventVO;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** 每个订阅独立读取已提交事件。非阻塞写入最多保留一页，断线或积压不会占用任务工作线程。 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class TaskEventController {
    private static final long POLL_MILLIS = 100;
    private final ExecutorService subscribers = Executors.newVirtualThreadPerTaskExecutor();
    private final CallerCredentials credentials;
    private final TaskEventService events;
    private final ObjectMapper mapper;
    private final TaskProgressSettings settings;
    private final TaskService tasks;
    private final AnswerHub previews;

    /** 首连和重连都在打开响应流前鉴权并校验游标，非法游标沿用任务接口的 400 响应。 */
    @GetMapping("/agent/tasks/{taskId}/events")
    public void subscribe(@PathVariable String taskId, @RequestHeader(value = "X-API-Key", defaultValue = "") String key,
                          @RequestHeader(value = "Last-Event-ID", required = false) String lastId,
                          HttpServletRequest request, HttpServletResponse response) throws IOException {
        String caller = credentials.authenticate(key);
        long after = events.start(taskId, caller, lastId);
        open(taskId, request, response, connection -> send(connection, taskId, caller, after));
    }

    /** 个人密钥鉴权后订阅临时正文。每条连接从快照开始，不消费可回放的进度编号。 */
    @GetMapping("/agent/tasks/{taskId}/stream")
    public void preview(@PathVariable String taskId, @RequestHeader(value = "X-API-Key", defaultValue = "") String key,
                        HttpServletRequest request, HttpServletResponse response) throws IOException {
        String caller = credentials.authenticate(key);
        String id = tasks.getOwned(taskId, caller).taskId();
        open(id, request, response, connection -> answers(connection, id, caller));
    }

    private void open(String taskId, HttpServletRequest request, HttpServletResponse response, Sender sender)
            throws IOException {
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Accel-Buffering", "no");
        AsyncContext context = request.startAsync();
        context.setTimeout(0);
        ServletOutputStream output = response.getOutputStream();
        Connection connection = new Connection(output);
        output.setWriteListener(connection);
        response.flushBuffer();
        subscribers.execute(TraceContext.wrap(() -> stream(context, connection, taskId, sender)));
    }

    /** 容器停机后停止轮询，避免中断正在执行的 JDBC 查询导致连接池报错。 */
    @EventListener(ContextClosedEvent.class)
    public void stop() {
        subscribers.shutdown();
    }

    private void stream(AsyncContext context, Connection connection, String taskId, Sender sender) {
        try (TraceContext ignored = TraceContext.forTask(TraceContext.traceId(), taskId)) {
            sender.send(connection);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | BusinessException disconnected) {
            log.debug("任务订阅断开或访问已失效");
        } catch (RuntimeException failure) {
            log.error("任务订阅停止 type={}", failure.getClass().getSimpleName());
        } finally {
            try {
                context.complete();
            } catch (IllegalStateException closed) {
                log.debug("容器已结束任务订阅");
            }
        }
    }

    /** 等待下一次查询及写出时不持有数据库连接。只有成功写出的业务帧才推进本地游标。 */
    private void send(Connection connection, String taskId, String caller, long after)
            throws IOException, InterruptedException {
        Duration heartbeat = settings.heartbeat();
        long nextBeat = System.nanoTime() + heartbeat.toNanos();
        while (!connection.closed && !subscribers.isShutdown() && !Thread.currentThread().isInterrupted()) {
            TaskEventService.Batch batch = events.read(taskId, caller, after);
            for (TaskEventVO event : batch.events()) {
                connection.write("id: " + event.eventId() + "\ndata: " + mapper.writeValueAsString(event) + "\n\n");
                after = event.eventId();
            }
            if (batch.end()) {
                return;
            }
            if (System.nanoTime() - nextBeat >= 0) {
                connection.write(": keep-alive\n\n");
                nextBeat = System.nanoTime() + heartbeat.toNanos();
            }
            if (batch.events().isEmpty()) {
                connection.awaitPoll(Math.min(POLL_MILLIS, Math.max(1, heartbeat.toMillis())));
            }
        }
    }

    private void answers(Connection connection, String id, String caller) throws IOException, InterruptedException {
        AnswerHub.Snapshot previous = null;
        long seq = 0;
        long nextBeat = System.nanoTime() + settings.heartbeat().toNanos();
        while (!connection.closed && !subscribers.isShutdown() && !Thread.currentThread().isInterrupted()) {
            AnswerHub.Snapshot now = previews.snapshot(id);
            if (tasks.getOwned(id, caller).isTerminal()) {
                return;
            }
            boolean reset = previous == null || previous.step() != now.step() || previous.attempt() != now.attempt();
            if (reset || now.text().length() > previous.text().length()) {
                String text = reset ? now.text() : now.text().substring(previous.text().length());
                seq = reset ? 0 : seq + 1;
                frame(connection, reset ? "snapshot" : "delta", new Frame(id, now.step(), now.attempt(), seq, text));
            }
            if (now.limited() && (reset || !previous.limited())) {
                frame(connection, "limit", new Frame(id, now.step(), now.attempt(), ++seq, ""));
            }
            previous = now;
            if (System.nanoTime() >= nextBeat) {
                connection.write(": keep-alive\n\n");
                nextBeat = System.nanoTime() + settings.heartbeat().toNanos();
            }
            connection.awaitPoll(POLL_MILLIS);
        }
    }

    private void frame(Connection connection, String event, Frame data) throws IOException, InterruptedException {
        connection.write("event: " + event + "\ndata: " + mapper.writeValueAsString(data) + "\n\n");
    }

    /** 每次连接从序号零开始，重试或跨步强制替换预览。 */
    private record Frame(String taskId, int step, int attempt, long seq, String text) {
    }

    /** 订阅只持有独立的连接与本连接的游标。 */
    private interface Sender {
        void send(Connection connection) throws IOException, InterruptedException;
    }

    /** 容器只负责通知可写，单个虚拟线程负责有序写入。慢端超时后丢弃本连接的未发页。 */
    @RequiredArgsConstructor
    static final class Connection implements WriteListener {
        private final ServletOutputStream output;
        private final Semaphore writable = new Semaphore(0);
        private volatile boolean closed;

        /** 首次可写或从背压中恢复时唤醒发件线程。 */
        @Override
        public void onWritePossible() {
            writable.release();
        }

        /** 客户端离线时同时唤醒轮询和写入等待。 */
        @Override
        public void onError(Throwable error) {
            closed = true;
            writable.release();
        }

        void awaitPoll(long millis) throws InterruptedException {
            writable.tryAcquire(millis, TimeUnit.MILLISECONDS);
        }

        void write(String frame) throws IOException, InterruptedException {
            awaitWritable();
            output.write(frame.getBytes(StandardCharsets.UTF_8));
            awaitWritable();
            output.flush();
        }

        private void awaitWritable() throws IOException, InterruptedException {
            while (!closed && !output.isReady()) {
                if (!writable.tryAcquire(5, TimeUnit.SECONDS)) {
                    throw new IOException("订阅写入超时");
                }
            }
            if (closed) {
                throw new IOException("订阅已断开");
            }
        }
    }
}
