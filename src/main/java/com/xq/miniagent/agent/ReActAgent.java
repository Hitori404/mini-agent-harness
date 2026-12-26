package com.xq.miniagent.agent;

import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.session.ConversationContext;
import com.xq.miniagent.session.ConversationTurn;
import com.xq.miniagent.session.SessionMemory;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.RunResourceProvider;
import com.xq.miniagent.tool.RunResources;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolRegistry;
import com.xq.miniagent.tool.ToolResult;

import java.util.List;

/** 在同一会话锁内恢复历史、执行任务并提交成功的问答。 */
public final class ReActAgent implements Agent {

    private static final System.Logger logger = System.getLogger(ReActAgent.class.getName());
    private final Object[] sessionLocks = new Object[128];
    private final ChatModel chatModel;
    private final SessionStore sessionStore;
    private final RunResourceProvider resourceProvider;
    private final AgentOptions options;

    /**
     * 建立可由同一应用共享的执行器。
     * @param chatModel 调用方提供的模型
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
        // 复用固定数量的锁，避免按历史会话数无限增加锁对象。
        for (int index = 0; index < sessionLocks.length; index++) {
            sessionLocks[index] = new Object();
        }
    }

    /** 持有会话锁运行 request，使用 traceId 保存成功问答，返回回答与用量。 */
    @Override
    public AgentResult Run(AgentRequest request, String traceId) {
        request.Validate();
        int lockIndex = Math.floorMod(request.sessionId().hashCode(), sessionLocks.length);
        synchronized (sessionLocks[lockIndex]) {
            RunState state = Resume(request, traceId, null);
            sessionStore.Save(request.sessionId(), state.context().memory(), state.Turn(traceId));
            return state.Result();
        }
    }

    /** 用 request 和 taskId 执行或恢复任务。checkpoints 为空时直接执行，返回待提交的最终现场。 */
    public RunState Resume(AgentRequest request, String taskId, CheckpointStore checkpoints) {
        request.Validate();
        RunState state = checkpoints == null ? null : checkpoints.Load();
        if (state != null) {
            if (!state.taskId().equals(taskId) || !state.request().equals(request)) {
                throw new IllegalArgumentException("检查点与任务不匹配。");
            }
            if (state.phase() == RunState.Phase.FINISH) {
                return state;
            }
        }
        String sessionId = request.sessionId();
        try (RunResources resources = resourceProvider.Open(sessionId, state == null ? request.skill() : null)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            if (state == null) {
                SessionMemory memory = sessionStore.LoadMemory(sessionId);
                List<ConversationTurn> recent = sessionStore.LoadRecent(sessionId, memory.compressedThrough());
                ConversationContext conversation = new ConversationContext(memory, recent, request.message(),
                        resources.SkillText(), options.contextTokens());
                state = RunState.Initial(request, taskId, options, conversation.Snapshot(), tools.Definitions(), tools.Identities());
            } else {
                tools.Restore(state.identities());
            }
            return Execute(state, tools, checkpoints);
        }
    }

    /** 从 state 开始，用 tools 执行每项调用，调用前后向 checkpoints 提交现场。 */
    private RunState Execute(RunState state, ToolRegistry tools, CheckpointStore checkpoints) {
        // 每次循环只执行一个外部调用，保存成功后才能推进。
        while (state.phase() != RunState.Phase.FINISH) {
            if (state.round() == 8 && state.phase() == RunState.Phase.EXECUTE_TOOL) {
                throw new IllegalStateException("已达到 8 轮模型调用上限，模型仍要求使用工具。");
            }
            ConversationContext conversation = new ConversationContext(state.context());
            List<ChatMessage> messages = state.input();
            if (state.phase() == RunState.Phase.CALL_MODEL && !state.started()) {
                messages = conversation.Messages(chatModel, state.AvailableTools());
            }
            if (state.started() && state.phase() == RunState.Phase.EXECUTE_TOOL) {
                tools.CheckRetry(state.Call(), state.identities().get(state.Call().name()));
            }
            state = state.Begin(conversation.Snapshot(), messages);
            if (checkpoints != null) {
                checkpoints.Save(state);
            }
            logger.log(System.Logger.Level.INFO, "taskId={0} round={1} step={2} phase={3}",
                    state.taskId(), state.round(), state.step(), state.phase());
            if (state.phase() == RunState.Phase.CALL_MODEL) {
                ModelReply reply = chatModel.Chat(state.input(), state.AvailableTools());
                state = state.AfterModel(reply, conversation);
            } else {
                ToolCall call = state.Call();
                state = state.AfterTool(tools.Execute(call, state.ExecutionContext()), tools.DisplayName(call.name()));
            }
            if (checkpoints != null) {
                checkpoints.Save(state);
            }
        }
        return state;
    }
}
