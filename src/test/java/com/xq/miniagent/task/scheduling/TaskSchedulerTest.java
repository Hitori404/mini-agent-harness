package com.xq.miniagent.task.scheduling;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.xq.miniagent.workbench.TaskAgent;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.sandbox.service.SessionSandboxService;
import com.xq.miniagent.tool.ExampleRunResourceProvider;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.service.ApprovalService;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.task.service.TaskExecutionService;
import com.xq.miniagent.task.service.TaskRecoveryService;
import com.xq.miniagent.task.service.TaskRetryService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 从定时扫描入口验证领取和提交的异步边界，不连接数据库或模型。 */
@Timeout(15)
class TaskSchedulerTest {
    private final TaskExecutionService execution = mock(TaskExecutionService.class);
    private final TaskRetryService retry = mock(TaskRetryService.class);
    private final TaskAgent agent = mock(TaskAgent.class);
    private final TaskScheduler scheduler = new TaskScheduler(execution, mock(TaskRecoveryService.class), retry,
            mock(StepJournalService.class), agent, new ObjectMapper(),
            mock(SessionSandboxService.class), mock(ExampleRunResourceProvider.class), mock(ApprovalService.class),
            mock(com.xq.miniagent.task.AnswerHub.class));

    @Test
    @DisplayName("提交故障只暂停任务，日志保留受理编号和任务编号且不泄露底层消息")
    void reportsFailureInsideClaimedTaskContext() {
        String request = """
                {"sessionId":"s","message":"private-message"}
                """;
        TaskRecord task = new TaskRecord("task-1", "submission", "s", 1, "RUNNING", "FINISH",
                request, null, null, null, false, 0, null);
        RunState finished = mock(RunState.class);
        when(execution.listDue()).thenReturn(List.of(task.taskId()));
        when(execution.claim(task.taskId())).thenReturn(task);
        when(agent.resumeWithResources(any(), eq(task.taskId()), any(), any())).thenReturn(finished);
        doThrow(new IllegalStateException("private-data")).when(execution).complete(task, finished);

        List<ILoggingEvent> failures = scanAndCollectErrors();

        assertEquals(1, failures.size());
        ILoggingEvent event = failures.getFirst();
        assertEquals("submission", event.getMDCPropertyMap().get("traceId"));
        assertEquals(task.taskId(), event.getMDCPropertyMap().get("taskId"));
        assertFalse(event.getFormattedMessage().contains("private"));
        assertNull(event.getThrowableProxy());
        verify(execution, never()).fail(any(), any(), any());
        verifyNoInteractions(retry);
    }

    @Test
    @DisplayName("竞争领取失败不会调用模型、提交结果或报告故障")
    void skipsLostClaim() {
        when(execution.listDue()).thenReturn(List.of("lost"));
        when(execution.claim("lost")).thenReturn(null);
        assertEquals(List.of(), scanAndCollectErrors());
        verify(execution).claim("lost");
        verifyNoInteractions(agent, retry);
        verify(execution, never()).complete(any(), any());
    }

    /** 事件在工作线程仍持有 MDC 时立即复制，关闭调度器等待任务完成后再读取。 */
    private List<ILoggingEvent> scanAndCollectErrors() {
        Logger logger = (Logger) LoggerFactory.getLogger(TaskScheduler.class);
        List<ILoggingEvent> events = new CopyOnWriteArrayList<>();
        AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent event) {
                if (event.getLevel() == Level.ERROR) {
                    event.prepareForDeferredProcessing();
                    events.add(event);
                }
            }
        };
        appender.start();
        logger.addAppender(appender);
        try (TraceContext ignored = TraceContext.forTask("outer", null)) {
            scheduler.scan();
            assertEquals("outer", TraceContext.traceId());
        } finally {
            scheduler.stop();
            logger.detachAppender(appender);
            appender.stop();
        }
        return events;
    }
}
