package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.convert.ApprovalConverter;
import com.xq.miniagent.task.dto.ApprovalDecisionDTO;
import com.xq.miniagent.task.entity.ApprovalEntity;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.ApprovalMapper;
import com.xq.miniagent.task.mapper.SessionOwnerMapper;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.service.ApprovalService;
import com.xq.miniagent.task.service.StepJournalService;
import com.xq.miniagent.task.service.TaskQueueService;
import com.xq.miniagent.task.service.impl.ApprovalPreviewer.Preview;
import com.xq.miniagent.task.vo.ApprovalPreviewVO;
import com.xq.miniagent.task.vo.ApprovalVO;
import com.xq.miniagent.tool.ToolFailure;
import com.xq.miniagent.tool.ToolIdentity;
import com.xq.miniagent.tool.ToolRegistry;
import com.xq.miniagent.workbench.service.ConnectorService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 申请发生在登记前。文件读取不持数据库锁，登记、申请与决定各自使用短事务。 */
@Service
@RequiredArgsConstructor
public class ApprovalServiceImpl implements ApprovalService {
    private static final String WAITING = "WAITING_APPROVAL";
    private static final String UNSAFE = "操作无法安全预览或执行权限已失效。";
    private static final String TIMEOUT = "工具审批已超时。";
    private static final Set<String> EXEMPT = Set.of("current_time", "read_file", "list_files", "search_files");

    private final TaskMapper tasks;
    private final ApprovalMapper approvals;
    private final ConnectorService connectors;
    private final SessionOwnerMapper owners;
    private final CallerCredentials credentials;
    private final TaskQueueService queue;
    private final StepJournalService journal;
    private final ApprovalConverter converter;
    private final ApprovalPreviewer previewer;
    private final TransactionTemplate transaction;
    private final TaskEventWriter events;

    /** {@inheritDoc} 用实际恢复的目录比对检查点，不能以远端名称含 read 为由免审。 */
    @Override
    public boolean beginTool(TaskRecord task, RunState state, ToolRegistry tools) {
        if (!task.taskId().equals(state.taskId()) || !task.sessionId().equals(state.request().sessionId())) {
            throw new BusinessException(TaskErrorCode.CHECKPOINT_MISMATCH);
        }
        ToolIdentity identity = state.CurrentIdentity();
        boolean matches = identity != null && tools.matchesApproval(identity);
        boolean exempt = matches && identity.serviceId() == null && EXEMPT.contains(identity.originalName());
        Preview preview = matches && !exempt ? preview(state, state.attempt()) : null;
        return Boolean.TRUE.equals(transaction.execute(tx -> {
            boolean authorized = lockOwner(task);
            queue.requireHead(task);
            TaskRecord current = tasks.lockTask(task.taskId());
            if (!"RUNNING".equals(current.status())) {
                throw new BusinessException(TaskErrorCode.NOT_RUNNING);
            }
            RunState previous = journal.load(task.taskId());
            checkPosition(previous, state);
            if (authorized && exempt) {
                journal.save(state);
                return true;
            }
            return checkApproval(current, state, authorized ? preview : null, tools);
        }));
    }

    /** 重新比较锁内的操作和位置，防止校验期间检查点已经被其他事务推进。 */
    private void checkPosition(RunState previous, RunState state) {
        if (previous == null || previous.phase() != RunState.Phase.EXECUTE_TOOL
                || previous.step() != state.step() || previous.attempt() + 1 != state.attempt()
                || !previous.Call().equals(state.Call()) || !previous.identities().equals(state.identities())) {
            throw new BusinessException(TaskErrorCode.POSITION_CHANGED);
        }
    }

    private Preview preview(RunState state, int attempt) {
        try {
            return previewer.build(state, attempt);
        } catch (IllegalArgumentException | ToolFailure unsafe) {
            // 拒绝执行，异常原文可能包含路径或参数。任务只记录固定的失败原因。
            return null;
        }
    }

    /** 只有相同尝试可沿用批准。更换预览时保留原决定，在同一事务中作废并重新申请。 */
    private boolean checkApproval(TaskRecord task, RunState state, Preview preview, ToolRegistry tools) {
        ApprovalEntity prior = approvals.latest(task.taskId());
        if (prior != null && "APPROVED".equals(prior.getApprovalStatus())
                && prior.getStepNo() == state.step() && prior.getAttemptNo() == state.attempt()) {
            if (!approvals.valid(prior.getApprovalId())) {
                requireOne(approvals.invalidate(prior.getApprovalId(), TIMEOUT));
                transition(task, "FAILED", TIMEOUT);
                return false;
            }
            if (preview != null && prior.getOwnerId().equals(task.submittedBy())
                    && prior.getFingerprint().equals(preview.fingerprint())) {
                if (preview.view().path() != null) {
                    tools.guardWrite(state.Call().name(), preview.view().original());
                }
                journal.save(state);
                return true;
            }
            requireOne(approvals.invalidate(prior.getApprovalId(), preview == null ? UNSAFE : "审阅内容已变化。"));
        }
        if (preview == null) {
            transition(task, "FAILED", UNSAFE);
            return false;
        }
        String id = UUID.randomUUID().toString();
        requireOne(approvals.request(state, id, preview.summary(), preview.fingerprint(), state.Call().name()));
        transition(task, WAITING, null);
        events.required(state, id);
        return false;
    }

    /** {@inheritDoc} */
    @Override
    public List<ApprovalVO> list(String taskId, String caller) {
        TaskRecord task = owned(taskId, caller);
        return approvals.listOwned(task.taskId(), caller, null).stream()
                .map(row -> converter.toVO(row, null)).toList();
    }

    /** {@inheritDoc} 现场变化后不把新内容当成旧申请的预览，决定后的历史只展示摘要。 */
    @Override
    public ApprovalVO get(String taskId, String id, String caller) {
        TaskRecord task = owned(taskId, caller);
        List<ApprovalEntity> rows = approvals.listOwned(task.taskId(), caller, id);
        if (rows.isEmpty()) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        ApprovalEntity row = rows.getFirst();
        ApprovalPreviewVO view = null;
        if ("WAITING".equals(row.getApprovalStatus())) {
            RunState state = journal.load(task.taskId());
            if (state != null && task.sessionId().equals(state.request().sessionId())
                    && state.phase() == RunState.Phase.EXECUTE_TOOL) {
                Preview current = preview(state, state.attempt() + 1);
                if (current != null && row.getFingerprint().equals(current.fingerprint())) {
                    view = current.view();
                }
            }
            if (!row.getApprovalId().equals(owned(taskId, caller).approvalId())) {
                view = null;
            }
        }
        return converter.toVO(row, view);
    }

    private TaskRecord owned(String taskId, String caller) {
        TaskRecord task = tasks.getOwned(taskId, caller);
        if (task == null) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        return task;
    }

    /** {@inheritDoc} */
    @Override
    public TaskRecord decide(String taskId, String id, String caller, ApprovalDecisionDTO request) {
        TaskRecord task = owned(taskId, caller);
        if (request.reason() != null) {
            previewer.requireSafe(request.reason());
        }
        return handle(task, id, caller, request);
    }

    /** {@inheritDoc} */
    @Override
    public TaskRecord cancel(TaskRecord task, String caller) {
        return handle(task, task.approvalId(), caller, null);
    }

    /** 不在锁外依据陈旧状态接受决定。迟到时先提交超时与交接，再向调用方报告冲突。 */
    private TaskRecord handle(TaskRecord task, String id, String caller, ApprovalDecisionDTO request) {
        TaskRecord result = transaction.execute(tx -> {
            if (!lockOwner(task) || !caller.equals(task.submittedBy())) {
                throw new BusinessException(TaskErrorCode.NOT_FOUND);
            }
            if (!queue.isHead(task.sessionId(), task.taskId())) {
                return null;
            }
            TaskRecord current = tasks.lockTask(task.taskId());
            if (!WAITING.equals(current.status()) || !id.equals(current.approvalId())) {
                return null;
            }
            String decision = request == null ? null : request.decision().name();
            boolean approve = "APPROVE".equals(decision);
            if (approve && revoked(current)) {
                requireOne(approvals.invalidate(id, UNSAFE));
                transition(current, "FAILED", UNSAFE);
                return null;
            }
            String status = approve ? "APPROVED" : "REJECTED";
            if (request == null) {
                status = "CANCELLED";
            }
            String reason = request == null ? "所有者取消任务。" : request.reason();
            if (approvals.settle(id, status, decision, caller, reason) != 1) {
                expire(current);
                return null;
            }
            transition(current, approve ? "PENDING" : "CANCELLED", null);
            if (request != null) {
                events.decided(journal.load(current.taskId()), id, approve);
            }
            if (!approve) {
                events.terminal(current.taskId(), TaskEventType.TASK_CANCELLED, id);
            }
            return tasks.lockTask(task.taskId());
        });
        if (result == null) {
            throw new BusinessException(TaskErrorCode.STALE_APPROVAL);
        }
        return result;
    }

    /** {@inheritDoc} 扫描只返回候选，按归属、队列、任务的顺序加锁后复核。 */
    @Override
    public void expireDue() {
        for (String taskId : approvals.listDue(credentials.activeOwners())) {
            TaskRecord task = queue.getTask(taskId);
            try (TraceContext ignored = TraceContext.forTask(task.submissionTraceId(), taskId)) {
                transaction.executeWithoutResult(tx -> inspectHead(task));
            }
        }
    }

    private void inspectHead(TaskRecord task) {
        boolean authorized = lockOwner(task);
        if (!queue.isHead(task.sessionId(), task.taskId())) {
            return;
        }
        TaskRecord current = tasks.lockTask(task.taskId());
        if (!authorized && (WAITING.equals(current.status()) || "PENDING".equals(current.status()))) {
            ApprovalEntity last = approvals.latest(task.taskId());
            if (last != null && ("WAITING".equals(last.getApprovalStatus())
                    || "APPROVED".equals(last.getApprovalStatus()))) {
                approvals.invalidate(last.getApprovalId(), UNSAFE);
            }
            transition(current, "FAILED", UNSAFE);
        } else if (WAITING.equals(current.status())) {
            expire(current);
        }
    }

    private void expire(TaskRecord task) {
        if (approvals.settle(task.approvalId(), "EXPIRED", null, null, TIMEOUT) == 1) {
            transition(task, "FAILED", TIMEOUT);
        }
    }

    /** 版本随改址、停用或白名单调整失效。旧协议没有按消息授权，沿用原有派发检查。 */
    private boolean revoked(TaskRecord task) {
        RunState state = journal.load(task.taskId());
        if (state == null || state.request().options() == null || state.phase() != RunState.Phase.EXECUTE_TOOL) {
            return false;
        }
        ToolIdentity identity = state.CurrentIdentity();
        return identity != null && identity.serviceId() != null && !connectors.allowed(identity.serviceId());
    }

    private boolean lockOwner(TaskRecord task) {
        String owner = owners.selectOwnerForUpdate(task.sessionId()).orElse("");
        return owner.equals(task.submittedBy()) && credentials.activeOwners().contains(owner);
    }

    private void transition(TaskRecord task, String status, String error) {
        requireOne(approvals.transition(task.taskId(), task.status(), status, error));
        if ("FAILED".equals(status)) {
            events.terminal(task.taskId(), TaskEventType.TASK_FAILED, task.approvalId());
        }
        if ("CANCELLED".equals(status) || "FAILED".equals(status)) {
            queue.advance(task);
        }
    }

    private void requireOne(int rows) {
        if (rows != 1) {
            throw new BusinessException(TaskErrorCode.STALE_APPROVAL);
        }
    }
}
