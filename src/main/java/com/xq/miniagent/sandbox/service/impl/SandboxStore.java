package com.xq.miniagent.sandbox.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.sandbox.SandboxFault;
import com.xq.miniagent.sandbox.entity.SandboxBinding;
import com.xq.miniagent.sandbox.entity.SandboxBinding.State;
import com.xq.miniagent.sandbox.mapper.SandboxBindingMapper;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.mapper.SessionOwnerMapper;
import com.xq.miniagent.task.mapper.SessionQueueMapper;
import com.xq.miniagent.task.mapper.StepAttempt;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.mapper.TaskStepMapper;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.tool.ToolExecutionContext;
import com.xq.miniagent.tool.UnknownToolOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 管理沙箱短事务。远端调用和文件内容的准备都在事务外，锁顺序沿用归属、队列、任务、尝试。 */
@Component
@RequiredArgsConstructor
final class SandboxStore {
    private final SandboxBindingMapper bindings;
    private final SessionOwnerMapper owners;
    private final SessionQueueMapper queues;
    private final TaskMapper tasks;
    private final TaskStepMapper steps;
    private final StepJournalService journal;
    private final CallerCredentials credentials;
    private final TransactionTemplate transaction;

    SandboxBinding get(String sessionId) {
        return bindings.selectById(sessionId);
    }

    List<String> listSessions(long idleMillis) {
        return bindings.listSessions(idleMillis);
    }

    /** 先持久化本次创建标识。进程在后续任意位置中断时，恢复只能查询原标识。 */
    SandboxBinding reserve(TaskRecord task) {
        return transaction.execute(status -> {
            String owner = lockHead(task);
            SandboxBinding binding = new SandboxBinding();
            binding.setOwnerId(owner);
            binding.setSessionId(task.sessionId());
            binding.setTicket(UUID.randomUUID().toString());
            binding.setState(State.CREATING);
            requireChange(bindings.insert(binding));
            return binding;
        });
    }

    void activate(SandboxBinding binding, TaskRecord task) {
        transaction.executeWithoutResult(status -> {
            if (!lockHead(task).equals(binding.getOwnerId())) {
                throw new SandboxFault(SandboxFault.Kind.REJECTED);
            }
            transition(binding, State.LEASED);
        });
    }

    private String lockHead(TaskRecord task) {
        String owner = owners.lockOwner(task.sessionId());
        if (!credentials.activeOwners().contains(owner)
                || !task.taskId().equals(queues.lockHead(task.sessionId()))
                || !"RUNNING".equals(tasks.lockTask(task.taskId()).status())) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        return owner;
    }

    /** 登记凭据与原子替换同处一个锁窗口。替换后数据库提交丢失时走 UNKNOWN，绝不重写。 */
    void commit(SandboxBinding lease, TaskRecord task, ToolExecutionContext attempt, String arguments, Runnable replace) {
        transaction.executeWithoutResult(status -> {
            String owner = lockHead(task);
            SandboxBinding current = bindings.lockBinding(task.sessionId());
            RunState state = journal.load(task.taskId());
            if (current == null || current.getState() != State.LEASED || !owner.equals(current.getOwnerId())
                    || !lease.getTicket().equals(current.getTicket())
                    || !lease.getSandboxId().equals(current.getSandboxId())
                    || current.hasReceipt(attempt)
                    || state == null || !state.started() || state.phase() != RunState.Phase.EXECUTE_TOOL
                    || !Set.of("write_file", "edit_file").contains(state.Call().name()) || !attempt.equals(state.ExecutionContext())
                    || !arguments.equals(state.Call().argumentsJson())
                    || !"RUNNING".equals(steps.lockStatus(StepAttempt.of(state)))) {
                throw new UnknownToolOutcome();
            }
            replace.run();
            requireChange(bindings.recordWrite(lease.getTicket(), attempt));
        });
    }

    /** 队列锁内作出不可复用的决定，再释放锁调用管理服务。后续任务会先确认停用结果。 */
    boolean retireIfIdle(SandboxBinding binding, long idleMillis) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            String session = binding.getSessionId();
            if (!queues.lockHead(session).isEmpty() || !bindings.isIdle(session, idleMillis)) {
                return false;
            }
            transition(binding, State.RETIRING);
            return true;
        }));
    }

    void transition(SandboxBinding binding, State next) {
        requireChange(bindings.transition(binding, next));
        binding.setState(next);
    }

    void forget(SandboxBinding binding) {
        requireChange(bindings.forget(binding.getTicket()));
    }

    private void requireChange(int rows) {
        if (rows != 1) {
            throw new SandboxFault(SandboxFault.Kind.UNCERTAIN);
        }
    }
}
