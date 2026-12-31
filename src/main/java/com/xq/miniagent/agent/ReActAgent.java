package com.xq.miniagent.agent;

import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.session.ConversationContext;
import com.xq.miniagent.session.ConversationTurn;
import com.xq.miniagent.session.SessionMemory;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.RunResourceProvider;
import com.xq.miniagent.tool.RunResources;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolRegistry;
import com.xq.miniagent.tool.ToolResult;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/** 直接执行与检查点恢复共用同一循环。前者持有会话锁并提交问答，后者由调用方保障串行执行。 */
@Slf4j
public final class ReActAgent implements ResumableAgent {

    private static final int SESSION_LOCK_COUNT = 128;
    private final Object[] sessionLocks = new Object[SESSION_LOCK_COUNT];
    private final ChatModel chatModel;
    private final SessionStore sessionStore;
    private final RunResourceProvider resourceProvider;
    private final AgentOptions options;

    /**
     * 建立可由同一应用共享的执行器。
     * @param chatModel 调用方持有的模型，单次任务结束时不关闭
     * @param sessionStore 读取和原子保存会话的实现
     * @param resourceProvider 每次任务单独准备资源
     * @param options 输入预算和计费单价
     */
    public ReActAgent(ChatModel chatModel, SessionStore sessionStore,
                      RunResourceProvider resourceProvider, AgentOptions options) {
        this.chatModel = chatModel;
        this.sessionStore = sessionStore;
        this.resourceProvider = resourceProvider;
        this.options = options;
        // 固定数量的锁限制内存占用；相同分桶的会话沿用原有串行语义。
        for (int index = 0; index < sessionLocks.length; index++) {
            sessionLocks[index] = new Object();
        }
    }

    /** {@inheritDoc} 直接调用复用请求编号标识任务，在同一把锁内读取、执行并提交会话。 */
    @Override
    public AgentResult Run(AgentRequest request, String traceId) {
        try (TraceContext ignored = TraceContext.forTask(traceId, traceId)) {
            request.Validate();
            int lockIndex = Math.floorMod(request.sessionId().hashCode(), sessionLocks.length);
            synchronized (sessionLocks[lockIndex]) {
                RunState state = resumeValidated(request, traceId, null, resourceProvider);
                sessionStore.Save(request.sessionId(), state.context().memory(), state.Turn(traceId));
                return state.Result();
            }
        }
    }

    /** {@inheritDoc} 调度器或独立执行器在调用前建立任务的日志上下文。 */
    @Override
    public RunState Resume(AgentRequest request, String taskId, CheckpointStore checkpoints) {
        return resumeWithResources(request, taskId, checkpoints, resourceProvider);
    }

    /** 使用调度器为本次已领取任务指定的资源，保留原检查点校验。已完成任务不再打开资源。 */
    public RunState resumeWithResources(AgentRequest request, String taskId, CheckpointStore checkpoints,
                                        RunResourceProvider resources) {
        request.Validate();
        return resumeValidated(request, taskId, checkpoints, resources);
    }

    /** 确认已保存的请求和标识都匹配，才能使用旧现场或重新打开该会话的工具。 */
    private RunState resumeValidated(AgentRequest request, String taskId, CheckpointStore checkpoints,
                                     RunResourceProvider provider) {
        RunState state = checkpoints == null ? null : checkpoints.Load();
        if (state != null) {
            if (!state.taskId().equals(taskId) || !state.request().equals(request)) {
                throw new IllegalArgumentException("检查点与任务不匹配。");
            }
            if (state.phase() == RunState.Phase.FINISH) {
                return state;
            }
        }
        // 恢复时使用现场中的技能和工具身份，避免载入变更后的指令或扩大任务的工具权限。
        String skill = state == null ? request.skill() : null;
        try (RunResources resources = provider.Open(request.sessionId(), skill)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            if (state == null) {
                state = initialize(request, taskId, resources, tools);
            } else {
                tools.Restore(state.identities());
            }
            return execute(state, tools, checkpoints);
        }
    }

    private RunState initialize(AgentRequest request, String taskId, RunResources resources, ToolRegistry tools) {
        String sessionId = request.sessionId();
        SessionMemory memory = sessionStore.LoadMemory(sessionId);
        List<ConversationTurn> recent = sessionStore.LoadRecent(sessionId, memory.compressedThrough());
        ConversationContext conversation = new ConversationContext(memory, recent, request.message(),
                resources.SkillText(), options.contextTokens());
        return RunState.initial(request, taskId, options, conversation.Snapshot(),
                tools.Definitions(), tools.Identities());
    }

    /** 每轮循环只执行一个外部操作。登记失败不得发出调用，结果未保存也不得进入下一步。 */
    private RunState execute(RunState state, ToolRegistry tools, CheckpointStore checkpoints) {
        while (state.phase() != RunState.Phase.FINISH) {
            ConversationContext conversation = new ConversationContext(state.context());
            state = state.narrow(tools, chatModel);
            RunState started = beginStep(state, tools, conversation);
            if (checkpoints != null && started.phase() == RunState.Phase.EXECUTE_TOOL) {
                checkpoints.beginTool(started, tools);
            } else if (checkpoints != null) {
                checkpoints.Save(started);
            }
            log.debug("执行外部调用 round={} step={} phase={} attempt={}",
                    started.round(), started.step(), started.phase(), started.attempt());
            state = executeStep(started, tools, conversation, checkpoints);
            if (checkpoints != null) {
                checkpoints.Save(state);
            }
        }
        return state;
    }

    /** 模型重试复用原输入，工具重试先核实原身份和幂等条件，核实通过后才增加尝试编号。 */
    private RunState beginStep(RunState state, ToolRegistry tools, ConversationContext conversation) {
        if (state.phase() == RunState.Phase.EXECUTE_TOOL) {
            if (state.round() == state.roundLimit()) {
                throw new IllegalStateException("已达到 " + state.roundLimit() + " 轮模型调用上限，模型仍要求使用工具。");
            }
            if (state.started()) {
                tools.CheckRetry(state.Call(), state.CurrentIdentity());
            }
        }
        List<ChatMessage> messages = state.input();
        if (state.phase() == RunState.Phase.CALL_MODEL && !state.started()) {
            messages = conversation.Messages(chatModel, state.AvailableTools());
        }
        return state.begin(conversation.Snapshot(), messages);
    }

    private RunState executeStep(RunState state, ToolRegistry tools, ConversationContext conversation,
                                 CheckpointStore checkpoints) {
        if (state.phase() == RunState.Phase.CALL_MODEL) {
            ModelReply reply = checkpoints == null ? chatModel.Chat(state.input(), state.AvailableTools())
                    : checkpoints.chat(state, chatModel);
            return state.afterModel(reply, conversation);
        }
        ToolCall call = state.Call();
        ToolResult result = tools.Execute(call, state.ExecutionContext());
        return state.AfterTool(result, tools.DisplayName(call.name()));
    }
}
