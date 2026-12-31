package com.xq.miniagent.task;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.auth.VisibleText;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.ModelFile;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.model.OpenAiChatModel;
import com.xq.miniagent.model.RejectedModelReply;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.tool.ToolArguments;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolFailure;
import com.xq.miniagent.tool.ToolIdentity;
import com.xq.miniagent.workbench.ModelVault;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import com.xq.miniagent.workbench.service.AnalysisService;
import com.xq.miniagent.workbench.service.AttachmentService;
import com.xq.miniagent.workbench.service.ConnectorService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/** 单实例有界预览，每个模型尝试独占缓存；订阅者只读快照，从不持有生产端队列。 */
@Component
@RequiredArgsConstructor
public final class AnswerHub {
    private static final int MAX_CHARS = 262_144;
    private final Semaphore slots = new Semaphore(64);
    private final ConcurrentHashMap<String, Attempt> running = new ConcurrentHashMap<>();
    private final CheckpointCodec codec;
    private final ModelMapper models;
    private final TaskMapper tasks;
    private final ObjectMapper json;
    private final AttachmentService attachments;
    private final AnalysisService analysis;
    private final ConnectorService connectors;

    /** 从已登记的尝试派发模型调用；旧配置继续整包读取，线程仅在实际调用期间可被中断。 */
    public ModelReply call(RunState state, ChatModel model) {
        String id = models.current().id();
        ModelMapper.Stored profile = ModelVault.STARTUP.equals(id) ? null : models.find(id);
        boolean streaming = profile != null && profile.streaming() && model instanceof OpenAiChatModel;
        VisibleText filter = streaming ? codec.newFilter() : null;
        Attempt attempt = new Attempt(state.step(), state.attempt(), streaming && slots.tryAcquire());
        running.put(state.taskId(), attempt);
        boolean awaitingCommit = false;
        try {
            if (tasks.getTask(state.taskId()).isTerminal()) {
                throw new Stopped();
            }
            List<ModelFile> files = state.request().options() == null || state.request().options().files().isEmpty()
                    ? List.of() : attachments.inputs(state.taskId(), state.request().options().files());
            if (!files.isEmpty() && (profile == null || !(model instanceof OpenAiChatModel)
                    || model.EstimateInput(state.input(), state.AvailableTools())
                    + files.stream().mapToLong(file -> (file.data().length + 2L) / 3).sum() > profile.contextTokens())) {
                throw new RejectedModelReply("当前模型输入容量不足。", 0L, 0L);
            }
            if (tasks.getTask(state.taskId()).isTerminal() || Thread.currentThread().isInterrupted()) {
                throw new Stopped();
            }
            if (!streaming) {
                ModelReply reply = files.isEmpty() ? model.Chat(state.input(), state.AvailableTools())
                        : ((OpenAiChatModel) model).complete(state.input(), state.AvailableTools(), files, null);
                if (state.request().options() != null) {
                    validateCalls(state, reply);
                }
                return reply;
            }
            ModelReply reply = ((OpenAiChatModel) model).complete(state.input(), state.AvailableTools(), files,
                    part -> attempt.append(filter.accept(part)));
            codec.newFilter().accept(reply.message().content() == null ? "" : reply.message().content());
            validateCalls(state, reply);
            attempt.append(filter.finish());
            // 最终文本在提交前仍可能被停止事务取走。含工具的说明不能作为最终部分正文保留。
            awaitingCommit = reply.message().toolCalls().isEmpty();
            return reply;
        } catch (IllegalArgumentException unsafe) {
            throw new RejectedModelReply("模型答复未通过安全检查。", null, null);
        } finally {
            boolean stopped = attempt.detach();
            if (!awaitingCommit || stopped) {
                release(state.taskId());
            }
            if (stopped) {
                throw new Stopped();
            }
        }
    }

    /** 队首的执行作用域退出时释放最终快照，包括成功提交、停止和回滚。重复释放不增加配额。 */
    public void release(String taskId) {
        Attempt removed = running.remove(taskId);
        if (removed != null && removed.reserved) {
            slots.release();
        }
    }

    /** 在停止事务提交后中断仍属于该任务的模型请求，绝不打断工具操作。 */
    public void interrupt(String taskId) {
        Attempt attempt = running.get(taskId);
        if (attempt != null) {
            attempt.cancel();
        }
    }

    /** 取得当前可见正文，缺少活跃尝试时返回空快照。 */
    public Snapshot snapshot(String taskId) {
        Attempt attempt = running.get(taskId);
        return attempt == null ? new Snapshot(0, 0, "", false) : attempt.snapshot();
    }

    /** 步骤、尝试、已检查的正文以及是否达到预览上限。 */
    public record Snapshot(int step, int attempt, String text, boolean limited) {
    }

    /** 停止先提交，工作线程只释放资源。 */
    public static final class Stopped extends RuntimeException {
    }

    /** 所有分片合并后校验整轮调用，任意一项无效时不派发前面的工具。 */
    private void validateCalls(RunState state, ModelReply reply) {
        Set<String> ids = new HashSet<>();
        ToolArguments parser = new ToolArguments(json);
        try {
            for (ToolCall call : reply.message().toolCalls()) {
                ToolIdentity identity = state.identities().get(call.name());
                if (state.round() >= state.roundLimit()) {
                    throw new ToolFailure("达到模型轮次上限，最后一轮禁止调用工具");
                }
                if (!ids.add(call.id()) || identity == null || !state.AvailableTools().contains(identity.definition())) {
                    throw new ToolFailure("工具编号重复或未授权");
                }
                parser.validate(identity.definition(), call.argumentsJson());
                if (state.request().options() != null) {
                    if (identity.serviceId() != null && !connectors.allowed(identity.serviceId())) {
                        throw new ToolFailure("工具授权已失效");
                    }
                    if ("execute_python".equals(call.name())) {
                        analysis.validate(call.argumentsJson(), state.request().options().files());
                    }
                }
            }
        } catch (ToolFailure invalid) {
            throw new RejectedModelReply(invalid.getMessage(), reply.inputTokens(), reply.outputTokens());
        }
    }

    private static final class Attempt {
        private final int step;
        private final int attempt;
        private final boolean reserved;
        private final StringBuilder text = new StringBuilder();
        // 轮询与多个订阅者复用同一快照，只有实际追加后才重新复制字符串。
        private Snapshot cached;
        private Thread worker = Thread.currentThread();
        private boolean limited;

        private Attempt(int step, int attempt, boolean reserved) {
            this.step = step;
            this.attempt = attempt;
            this.reserved = reserved;
        }

        synchronized void append(String delta) {
            if (!reserved || text.length() + delta.length() > MAX_CHARS) {
                limited = true;
            }
            if (!limited && worker != null) {
                text.append(delta);
            }
        }

        synchronized void cancel() {
            if (worker != null) {
                worker.interrupt();
                worker = null;
            }
        }

        synchronized boolean detach() {
            if (worker == null) {
                Thread.interrupted();
                return true;
            }
            worker = null;
            return false;
        }

        synchronized Snapshot snapshot() {
            if (cached == null || cached.text().length() != text.length() || cached.limited() != limited) {
                cached = new Snapshot(step, attempt, text.toString(), limited);
            }
            return cached;
        }
    }
}
