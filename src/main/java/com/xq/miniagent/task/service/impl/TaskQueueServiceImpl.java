package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.task.TaskProgressSettings;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.convert.TaskPersistenceConverter;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.enums.TaskEventType;
import com.xq.miniagent.task.mapper.ApprovalMapper;
import com.xq.miniagent.task.mapper.SessionOwnerMapper;
import com.xq.miniagent.task.mapper.SessionQueueMapper;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.service.TaskQueueService;
import com.xq.miniagent.tool.SessionDirectory;
import com.xq.miniagent.workbench.service.AttachmentService;
import com.xq.miniagent.workbench.service.ConnectorService;
import com.xq.miniagent.workbench.service.ModelService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/** 按归属行、队列行、任务行的顺序持锁，串行分配同一会话内的受理序号。 */
@Service
@RequiredArgsConstructor
public class TaskQueueServiceImpl implements TaskQueueService {
    private final SessionOwnerMapper owners;
    private final SessionQueueMapper queues;
    private final TaskMapper tasks;
    private final SessionDirectory directories;
    private final TaskPersistenceConverter converter;
    private final ObjectMapper mapper;
    private final ApprovalMapper approvals;
    private final TaskEventWriter events;
    private final TaskProgressSettings settings;
    private final ModelService models;
    private final ConnectorService connectors;
    private final AttachmentService attachments;

    /** {@inheritDoc} 旧入口也从代理开启完整事务。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public TaskRecord enqueue(AgentRequest request, String key, String traceId, String caller) {
        return enqueue(request, key, traceId, caller, null);
    }

    /** {@inheritDoc} 判重必须在锁内进行，重复请求不占用新序号。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public TaskRecord enqueue(AgentRequest request, String key, String traceId, String caller, String confirmation) {
        request.Validate();
        if (key != null && !key.matches("[!-~]{1,128}")) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        String sessionId = request.sessionId();
        models.lockForSubmission();
        bindOwner(sessionId, caller);
        queues.ensureRow(sessionId);
        long sequence = queues.lockNextSequence(sessionId);
        if (key != null) {
            TaskRecord previous = tasks.findByKey(sessionId, key);
            if (previous != null) {
                if (previous.approvalEnabled() && !caller.equals(previous.submittedBy())) {
                    throw new BusinessException(TaskErrorCode.NOT_FOUND);
                }
                return verifyDuplicate(previous, request);
            }
        }
        models.accept(caller, sessionId, confirmation);
        if (request.options() != null && !request.options().services().stream().allMatch(connectors::allowed)) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        String taskId = UUID.randomUUID().toString();
        tasks.insert(converter.toPendingTask(taskId, traceId, sessionId, sequence, key,
                mapper.writeValueAsString(request)));
        attachments.bind(caller, taskId, request);
        approvals.bind(taskId, caller, settings.approvalEnabled() || request.options() != null, settings.approvalTimeout().toNanos() / 1000);
        queues.append(sessionId, taskId);
        events.task(taskId, TaskEventType.TASK_ACCEPTED);
        return getTask(taskId);
    }

    /** 不能自动认领历史会话。即使没有数据库记录，原有文件目录也可能包含他人的数据。 */
    private void bindOwner(String sessionId, String caller) {
        owners.ensureRow(sessionId);
        String owner = owners.lockOwner(sessionId);
        if (!owner.isEmpty() && owner.equals(caller)) {
            return;
        }
        if (!owner.isEmpty() || owners.hasSessionData(sessionId) || directories.hasSessionDirectory(sessionId)) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        owners.bindOwner(sessionId, caller);
    }

    /** MySQL 可能调整 JSON 字段顺序，幂等比较使用反序列化后的请求内容。 */
    private TaskRecord verifyDuplicate(TaskRecord previous, AgentRequest request) {
        if (!request.equals(mapper.readValue(previous.requestJson(), AgentRequest.class))) {
            throw new BusinessException(TaskErrorCode.KEY_CONFLICT);
        }
        return previous;
    }

    /** {@inheritDoc} */
    @Override
    public TaskRecord getTask(String taskId) {
        TaskRecord task = tasks.getTask(taskId);
        if (task == null) {
            throw new BusinessException(TaskErrorCode.NOT_FOUND);
        }
        return task;
    }

    /** {@inheritDoc} 队列锁的生命周期必须覆盖调用方后续的条件更新。 */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public boolean isHead(String sessionId, String taskId) {
        return taskId.equals(queues.lockHead(sessionId));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void requireHead(TaskRecord task) {
        if (!isHead(task.sessionId(), task.taskId())) {
            throw new BusinessException(TaskErrorCode.NOT_HEAD);
        }
    }

    /** {@inheritDoc} 找不到后继时清空队首，待核实的任务仍然参与排队。 */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, rollbackFor = Exception.class)
    public void advance(TaskRecord task) {
        String next = tasks.lockNextTask(task.sessionId(), task.sequenceNo());
        if (queues.advance(task.sessionId(), task.taskId(), next) != 1) {
            throw new BusinessException(TaskErrorCode.NOT_HEAD);
        }
    }
}
