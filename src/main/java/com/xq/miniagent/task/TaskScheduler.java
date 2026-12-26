package com.xq.miniagent.task;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.ReActAgent;
import com.xq.miniagent.agent.RunState;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 单个应用调度到期的会话队首。工作线程独立领取任务，不跨模型和工具调用持有事务。 */
@Component("agentTaskScheduler")
@EnableScheduling
@ConditionalOnProperty(name = "agent.scheduling", matchIfMissing = true)
public class TaskScheduler implements org.springframework.beans.factory.SmartInitializingSingleton {
    private final TaskRecovery recovery;
    private static final Logger logger = LoggerFactory.getLogger(TaskScheduler.class);
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private final TaskRepository tasks;
    private final StepJournal journal;
    private final TaskRetry retry;
    private final TaskCompletionService completion;
    private final ReActAgent agent;
    private final ObjectMapper mapper;

    /**
     * 绑定队列 tasks、最终提交服务 completion、执行器 agent 和请求解码器 mapper。
     * 通过 journal 持久化现场，由 retry 安排重试，recovery 检查上次进程中断的任务。
     */
    public TaskScheduler(TaskRepository tasks, TaskCompletionService completion, ReActAgent agent,
                         ObjectMapper mapper, StepJournal journal, TaskRetry retry, TaskRecovery recovery) {
        this.recovery = recovery;
        this.retry = retry;
        this.journal = journal;
        this.tasks = tasks;
        this.completion = completion;
        this.agent = agent;
        this.mapper = mapper;
    }

    /** 在数据库初始化之后、Web 服务和定时任务启动之前完成恢复。 */
    @Override
    public void afterSingletonsInstantiated() {
        // 每项任务独立提交，恢复期间再次退出也不会重复处理已提交的队首。
        for (String taskId : tasks.InterruptedTasks()) {
            recovery.Recover(taskId);
        }
    }

    /** 一次扫描只看已到期的队首，重复扫描由数据库条件更新去重。 */
    @Scheduled(fixedDelayString = "${agent.scan-ms:1000}")
    public void Scan() {
        // 让不同会话独立等待外部服务。
        for (String taskId : tasks.Due()) {
            workers.execute(new Worker(taskId));
        }
    }

    /** 停止派发，等待已取得执行权的线程退出。 */
    @PreDestroy
    public void Stop() {
        workers.close();
    }

    /** 仅携带候选任务编号的单次执行。 */
    private final class Worker implements Runnable {
        private final String taskId;

        /** 保存本次尝试领取的 taskId。 */
        Worker(String taskId) {
            this.taskId = taskId;
        }

        /** 领取队首并执行。数据库故障保留现场供重启恢复，不写入伪造的失败或成功。 */
        @Override
        public void run() {
            try {
                TaskRecord task = tasks.Claim(taskId);
                if (task == null) {
                    return;
                }
                RunState state;
                try {
                    AgentRequest request = mapper.readValue(task.requestJson(), AgentRequest.class);
                    if (!task.sessionId().equals(request.sessionId())) {
                        throw new IllegalArgumentException("请求与获准会话不符。");
                    }
                    state = agent.Resume(request, taskId, new TaskCheckpoints(taskId, journal));
                } catch (com.xq.miniagent.tool.UnknownToolOutcome failure) {
                    retry.LostTool(task, null);
                    return;
                } catch (com.xq.miniagent.model.TemporaryModelFailure failure) {
                    retry.Retry(task, failure.UnconfirmedCost(), null);
                    return;
                } catch (com.xq.miniagent.model.RejectedModelReply failure) {
                    tasks.RejectModel(task, failure);
                    return;
                } catch (IllegalArgumentException exception) {
                    tasks.Fail(task, "INVALID", "任务参数或技能无效。");
                    return;
                } catch (IllegalStateException exception) {
                    tasks.Fail(task, "UPSTREAM", "模型或工具服务异常。");
                    return;
                }
                completion.Complete(task, state);
            } catch (RuntimeException exception) {
                logger.error("任务暂停 taskId={} type={}", taskId, exception.getClass().getSimpleName());
            }
        }
    }
}
