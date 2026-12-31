package com.xq.miniagent.task.scheduling;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.model.OpenAiChatModel;
import com.xq.miniagent.model.RejectedModelReply;
import com.xq.miniagent.model.TemporaryModelFailure;
import com.xq.miniagent.sandbox.SandboxFault;
import com.xq.miniagent.sandbox.service.SessionSandboxService;
import com.xq.miniagent.task.AnswerHub;
import com.xq.miniagent.task.ExecutionBudget;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.service.ApprovalService;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.task.service.TaskExecutionService;
import com.xq.miniagent.task.service.TaskRecoveryService;
import com.xq.miniagent.task.service.TaskRetryService;
import com.xq.miniagent.tool.ExampleRunResourceProvider;
import com.xq.miniagent.tool.UnknownToolOutcome;
import com.xq.miniagent.workbench.TaskAgent;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 仅在单实例模式派发到期队首。工作线程独立领取任务，外部调用不持有数据库事务。 */
@Slf4j
@Component("agentTaskScheduler")
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(name = "agent.scheduling", matchIfMissing = true)
public class TaskScheduler implements SmartInitializingSingleton {
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<String> activeSessions = ConcurrentHashMap.newKeySet();
    private final TaskExecutionService execution;
    private final TaskRecoveryService recovery;
    private final TaskRetryService retry;
    private final StepJournalService journal;
    private final TaskAgent agent;
    private final ObjectMapper mapper;
    private final SessionSandboxService sandboxes;
    private final ExampleRunResourceProvider resources;
    private final ApprovalService approvals;
    private final AnswerHub previews;

    /** 按独立周期续期及回收，等待模型、等待重试和 UNKNOWN 均不视为空闲。 */
    @Scheduled(fixedDelayString = "${agent.sandbox.interval}")
    public void maintainSandboxes() {
        sandboxes.maintain();
    }

    /** 在数据库初始化后、Web 和定时任务启动前逐项恢复，已提交的恢复不会被重复处理。 */
    @Override
    public void afterSingletonsInstantiated() {
        try (TraceContext ignored = TraceContext.forTask(null, null)) {
            for (String taskId : execution.listInterrupted()) {
                recovery.recover(taskId);
            }
        }
    }

    /** 扫描只产生候选，领取事务负责去重，不同会话可以并发执行。 */
    @Scheduled(fixedDelayString = "${agent.scan-ms:1000}")
    public void scan() {
        try (TraceContext ignored = TraceContext.forTask(null, null)) {
            approvals.expireDue();
            for (String taskId : execution.listDue()) {
                workers.execute(TraceContext.wrap(() -> claimAndRun(taskId)));
            }
        }
    }

    /** 停止派发并等待已启动的工作线程退出。 */
    @PreDestroy
    public void stop() {
        workers.close();
    }

    /** 未取得执行权时立即退出。数据库故障保留最后一次已提交的现场，由重启恢复。 */
    private void claimAndRun(String taskId) {
        TaskRecord task;
        try {
            task = execution.claim(taskId);
        } catch (RuntimeException failure) {
            log.error("领取任务失败 taskId={} type={}", taskId, failure.getClass().getSimpleName());
            return;
        }
        if (task == null) {
            return;
        }
        try (TraceContext ignored = TraceContext.forTask(task.submissionTraceId(), taskId)) {
            try {
                // 暂停事务已提交时上一次的 MCP 和沙箱可能尚未归还。不可把正在关闭的租约当成重启残留。
                if (!activeSessions.add(task.sessionId())) {
                    execution.defer(task);
                    return;
                }
                try {
                    execute(task);
                } finally {
                    previews.release(task.taskId());
                    activeSessions.remove(task.sessionId());
                }
            } catch (RuntimeException failure) {
                // 先在任务上下文中记录再恢复扫描上下文，不把驱动异常中的 SQL 和参数带入日志。
                log.error("任务暂停 type={}", failure.getClass().getSimpleName());
            }
        }
    }

    /** 只对执行阶段分类，最终提交失败必须保留 FINISH 现场，不能按模型失败重试。 */
    private void execute(TaskRecord task) {
        RunState state;
        try {
            AgentRequest request = mapper.readValue(task.requestJson(), AgentRequest.class);
            if (!task.sessionId().equals(request.sessionId())) {
                throw new IllegalArgumentException("请求与获准会话不符。");
            }
            state = agent.resumeWithResources(request, task.taskId(), new TaskCheckpoints(task, journal, approvals, previews),
                    (sessionId, skill) -> resources.openSandbox(sessionId, skill, sandboxes.open(task), request.options()));
        } catch (TaskCheckpoints.Paused | AnswerHub.Stopped paused) {
            // 申请或明确失败已提交，资源由执行循环关闭，后续仅由调度器重新领取。
            return;
        } catch (SandboxFault failure) {
            if (failure.kind() == SandboxFault.Kind.UNCERTAIN) {
                execution.defer(task);
                log.warn("沙箱状态待核实，保留当前队首");
            } else {
                execution.fail(task, "UPSTREAM", "沙箱未就绪或隔离校验失败。");
            }
            return;
        } catch (UnknownToolOutcome failure) {
            retry.handleLostTool(task, null);
            log.warn("工具结果不明，已按原工具的重试安全性处理");
            return;
        } catch (ExecutionBudget.Exhausted failed) {
            execution.fail(task, "UPSTREAM", failed.getMessage());
            return;
        } catch (OpenAiChatModel.StreamRefused refused) {
            execution.fail(task, "UPSTREAM", "模型服务拒绝了流式请求，请检查模型配置或关闭流式答复。");
            return;
        } catch (TemporaryModelFailure failure) {
            retry.retry(task, failure.UnconfirmedCost(), null);
            log.warn("模型请求暂时失败，已按重试策略处理 unconfirmedCost={}", failure.UnconfirmedCost());
            return;
        } catch (RejectedModelReply failure) {
            execution.rejectModel(task, failure);
            return;
        } catch (IllegalArgumentException failure) {
            execution.fail(task, "INVALID", "任务参数或技能无效。");
            return;
        } catch (IllegalStateException failure) {
            execution.fail(task, "UPSTREAM", "模型或工具服务异常。");
            return;
        }
        execution.complete(task, state);
        log.info("任务已完成 round={} step={}", state.round(), state.step());
    }
}
