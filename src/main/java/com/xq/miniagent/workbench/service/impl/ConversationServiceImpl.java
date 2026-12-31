package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.convert.TaskConverter;
import com.xq.miniagent.task.mapper.SessionOwnerMapper;
import com.xq.miniagent.task.service.TaskService;
import com.xq.miniagent.tool.ExampleRunResourceProvider;
import com.xq.miniagent.workbench.dto.SessionEditDTO;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import com.xq.miniagent.workbench.mapper.ConversationMapper;
import com.xq.miniagent.workbench.mapper.ConversationMapper.Detail;
import com.xq.miniagent.workbench.mapper.ConversationMapper.Flags;
import com.xq.miniagent.workbench.service.ConversationService;
import com.xq.miniagent.workbench.service.ModelService;
import com.xq.miniagent.workbench.vo.WorkspaceVO;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Conversation;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Hit;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Message;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Session;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 只读受理记录来恢复对话，不重提任务，不把未成功的消息写入模型记忆。 */
@Service
@RequiredArgsConstructor
public class ConversationServiceImpl implements ConversationService {
    private static final int PAGE_SIZE = 50;
    private final ConversationMapper conversations;
    private final SessionOwnerMapper owners;
    private final ExampleRunResourceProvider resources;
    private final TaskService tasks;
    private final TaskConverter converter;
    private final ModelService models;
    private final ObjectMapper json;
    private final CallerCredentials credentials;

    /** {@inheritDoc} */
    @Override
    public WorkspaceVO workspace(String caller) {
        return new WorkspaceVO(caller, models.canManage(caller), resources.listSkills(),
                credentials.resolutionEnabled());
    }

    /** {@inheritDoc} */
    @Override
    public List<Session> sessions(String caller) {
        return conversations.sessions(caller);
    }

    /** {@inheritDoc} */
    @Override
    public List<Hit> search(String caller, String query) {
        return conversations.search(caller, query.strip());
    }

    /** {@inheritDoc} 归属、记忆、任务状态和风险标志取自同一事务快照。 */
    @Override
    @Transactional(readOnly = true)
    public Conversation conversation(String caller, String id, long after) {
        Detail detail = conversations.detail(id, caller);
        if (detail == null || !id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        List<TaskRecord> records = tasks.listHistory(id, after, PAGE_SIZE + 1, caller);
        List<Message> messages = new ArrayList<>();
        if (!records.isEmpty()) {
            List<String> ids = records.stream().limit(PAGE_SIZE).map(TaskRecord::taskId).toList();
            Map<String, Flags> flags = conversations.flags(ids).stream()
                    .collect(Collectors.toMap(Flags::taskId, Function.identity()));
            Map<String, List<WorkspaceVO.Activity>> activity = conversations.activity(ids).stream()
                    .collect(Collectors.groupingBy(WorkspaceVO.Activity::taskId));
            for (TaskRecord task : records.subList(0, ids.size())) {
                messages.add(message(task, flags.get(task.taskId()), activity.getOrDefault(task.taskId(), List.of())));
            }
        }
        return new Conversation(detail.summary(), detail.longMemory(), messages, records.size() > PAGE_SIZE);
    }

    private Message message(TaskRecord task, Flags flags, List<WorkspaceVO.Activity> activity) {
        AgentRequest request = json.readValue(task.requestJson(), AgentRequest.class);
        boolean cancellable = "WAITING_APPROVAL".equals(task.status())
                || ("PENDING".equals(task.status()) && !flags.started());
        return new Message(request.message(), request.skill(), converter.toVO(task, TraceContext.traceId()),
                flags.risky(), cancellable, activity, request.options());
    }

    /** {@inheritDoc} 与受理使用同一归属行互斥。任务只能从非终态走向终态，无需锁定执行中的任务。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void edit(String caller, String id, SessionEditDTO edit) {
        if (!id.matches("[A-Za-z0-9_-]{1,64}") || !caller.equals(owners.selectOwnerForUpdate(id).orElse(null))) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        if (edit.title() != null && edit.title().isBlank()) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        if (Boolean.TRUE.equals(edit.archived()) && conversations.unfinished(id)) {
            throw new BusinessException(WorkbenchErrorCode.ACTIVE);
        }
        conversations.edit(id, edit);
    }
}
