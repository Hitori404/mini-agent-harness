package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.model.ModelFile;
import com.xq.miniagent.sandbox.AnalysisSandbox;
import com.xq.miniagent.sandbox.AnalysisSandbox.Artifact;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.mapper.SessionOwnerMapper;
import com.xq.miniagent.task.mapper.SessionQueueMapper;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.tool.ToolArguments;
import com.xq.miniagent.tool.ToolExecutionContext;
import com.xq.miniagent.tool.ToolFailure;
import com.xq.miniagent.workbench.mapper.VersionMapper;
import com.xq.miniagent.workbench.mapper.VersionMapper.Version;
import com.xq.miniagent.workbench.service.AnalysisService;
import com.xq.miniagent.workbench.service.AttachmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 沙箱内分析，事务外预写版本，再在所有权、队列、任务锁下复核尝试并一次发布。 */
@Service
@RequiredArgsConstructor
public class AnalysisServiceImpl implements AnalysisService {
    private final AnalysisSandbox sandbox;
    private final AttachmentService attachments;
    private final TaskMapper tasks;
    private final SessionQueueMapper queue;
    private final SessionOwnerMapper owners;
    private final VersionMapper versions;
    private final VersionStorage storage;
    private final CheckpointCodec codec;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;

    /** {@inheritDoc} */
    @Override
    public Request validate(String arguments, List<String> allowed) {
        Request request = json.treeToValue(new ToolArguments(json).parse(arguments), Request.class);
        if (!sandbox.enabled() || request.code() == null || request.code().isBlank() || request.code().length() > 32768
                || request.inputs() == null || request.outputs() == null || request.outputs().isEmpty()
                || request.outputs().size() > 5 || !allowed.containsAll(request.inputs())
                || request.inputs().size() != new HashSet<>(request.inputs()).size()
                || request.outputs().size() != new HashSet<>(request.outputs()).size()) {
            throw new ToolFailure("分析未获授权或文件清单无效");
        }
        try {
            request.outputs().forEach(storage::type);
        } catch (BusinessException invalid) {
            throw new ToolFailure("产物必须使用受支持的普通文件名");
        }
        codec.checkContent(arguments);
        return request;
    }

    /** {@inheritDoc} */
    @Override
    public String run(ToolExecutionContext context, String arguments) {
        String task = context.taskId();
        RunState state = check(context, arguments, true);
        List<String> allowed = state.request().options().files();
        Request request = validate(arguments, allowed);
        Set<String> selected = Set.copyOf(request.inputs());
        List<ModelFile> inputs = attachments.inputs(task, allowed).stream()
                .filter(file -> selected.contains(file.id())).toList();
        List<Artifact> results = sandbox.run(task, request.code(), inputs, request.outputs(), () -> tasks.hasStop(task));
        if (!request.outputs().equals(results.stream().map(Artifact::name).toList())) {
            throw new ToolFailure("产物清单不符");
        }
        // 暂存按上传者登记，事务回滚或停止后仍由过期清理负责回收。
        TaskRecord owner = tasks.getTask(task);
        List<AttachmentService.Item> files = new ArrayList<>();
        for (Artifact result : results) {
            files.add(attachments.upload(owner.submittedBy(), result.name(), new ByteArrayInputStream(result.data())));
        }
        return transaction.execute(tx -> publish(owner, context, arguments, files, true));
    }

    /** {@inheritDoc} */
    @Override
    public String capture(ToolExecutionContext context, String arguments, String result, boolean screenshot) {
        RunState state = check(context, arguments, false);
        TaskRecord task = tasks.getTask(context.taskId());
        byte[] data;
        String name;
        String summary;
        if (screenshot) {
            if (!"browser_screenshot".equals(state.CurrentIdentity().originalName())) {
                throw new ToolFailure("未获准截图");
            }
            String encoded = json.readTree(result).path("png").stringValue("");
            data = Base64.getDecoder().decode(encoded);
            if (data.length < 24 || ByteBuffer.wrap(data).getLong() != 0x89504e470d0a1a0aL) {
                throw new ToolFailure("截图格式无效");
            }
            name = "网页截图.png";
            summary = "已保存当前网页的截图。";
        } else {
            codec.checkContent(result);
            data = result.getBytes(StandardCharsets.UTF_8);
            name = "工具结果.txt";
            summary = "外部数据节选：" + result.substring(0, result.offsetByCodePoints(0, 2000));
        }
        AttachmentService.Item file = attachments.upload(task.submittedBy(), name, new ByteArrayInputStream(data));
        String receipt = transaction.execute(tx -> publish(task, context, arguments, List.of(file), false));
        return summary + "\n" + receipt;
    }

    private RunState check(ToolExecutionContext context, String arguments, boolean python) {
        RunState state = codec.decode(tasks.readCheckpoint(context.taskId(), false));
        if (state == null || state.phase() != RunState.Phase.EXECUTE_TOOL || !state.started()
                || !context.equals(state.ExecutionContext())
                || !arguments.equals(state.Call().argumentsJson()) || state.request().options() == null
                || python && (!state.request().options().python() || !"execute_python".equals(state.Call().name()))
                || !python && (state.CurrentIdentity().serviceId() == null
                || !state.request().options().services().contains(state.CurrentIdentity().serviceId()))
                || tasks.hasStop(context.taskId())) {
            throw new ToolFailure("分析操作已失效");
        }
        return state;
    }

    private String publish(TaskRecord task, ToolExecutionContext context, String arguments,
                           List<AttachmentService.Item> files, boolean python) {
        if (!task.submittedBy().equals(owners.lockOwner(task.sessionId()))) {
            throw new ToolFailure("分析任务归属已失效");
        }
        if (!task.taskId().equals(queue.lockHead(task.sessionId()))) {
            throw new ToolFailure("任务已离开队首");
        }
        if (!"RUNNING".equals(tasks.lockTask(task.taskId()).status())) {
            throw new ToolFailure("任务已结束");
        }
        RunState state = check(context, arguments, python);
        int position = state.step() * 5;
        StringBuilder receipt = new StringBuilder("已发布以下成果版本");
        for (AttachmentService.Item file : files) {
            if (versions.bind(file.id(), task.sessionId()) != 1) {
                throw new ToolFailure("未能发布成果版本");
            }
            versions.link(task.taskId(), file.id(), "OUTPUT", position++);
            receipt.append("\n").append(file.name()).append(" · ").append(file.id());
        }
        versions.publish(context, receipt.toString());
        return receipt.toString();
    }
}
