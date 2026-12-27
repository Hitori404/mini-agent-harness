package com.xq.miniagent.executor;

import com.xq.miniagent.agent.AgentOptions;
import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.ReActAgent;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.TemporaryModelFailure;
import com.xq.miniagent.session.CompletedTurn;
import com.xq.miniagent.session.ConversationTurn;
import com.xq.miniagent.session.SessionMemory;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.ExecutorResources;
import com.xq.miniagent.tool.ToolDefinition;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/**
 * taskId 和 traceId 分别标识任务与受理请求。只读输入包括请求 request、预算和单价 options、
 * 会话记忆 memory、未压缩问答 recent、技能正文 skillText、允许的本地工具名 tools 和远端定义 mcpTools。
 */
public record ExecutorTask(String taskId, String traceId, AgentRequest request, AgentOptions options,
                           SessionMemory memory, List<ConversationTurn> recent, String skillText,
                           Set<String> tools, List<ToolDefinition> mcpTools) implements SessionStore {

    /** 验证任务与技能，未提供的上下文按空会话处理。 */
    public ExecutorTask {
        if (taskId == null || !taskId.matches("[A-Za-z0-9_-]{1,48}") || traceId == null || traceId.isBlank()
                || request == null) {
            throw new IllegalArgumentException("任务输入不完整。");
        }
        request.Validate();
        options = options == null ? new AgentOptions(8192, null, null) : options;
        memory = memory == null ? new SessionMemory("", "", 0) : memory;
        recent = recent == null ? List.of() : List.copyOf(recent);
        tools = tools == null ? Set.of() : Set.copyOf(tools);
        mcpTools = mcpTools == null ? List.of() : List.copyOf(mcpTools);
        skillText = skillText == null ? "" : skillText;
        boolean hasSkill = request.skill() != null && !request.skill().isBlank();
        if (hasSkill == skillText.isEmpty() || skillText.getBytes(StandardCharsets.UTF_8).length > 16384) {
            throw new IllegalArgumentException("技能正文无效。");
        }
    }

    /** 通过 model、受信任的 mcpUrl 和解析器 mapper 从 checkpoints 继续，交回待提交的最终现场。 */
    public RunState Execute(ChatModel model, String mcpUrl, ObjectMapper mapper, CheckpointStore checkpoints) {
        var resources = new ExecutorResources(skillText, tools, mcpTools, mcpUrl, mapper);
        try {
            return new ReActAgent(model, this, resources, options).Resume(request, taskId, checkpoints);
        } catch (TemporaryModelFailure failure) {
            // 独立执行器没有调度器结算失败尝试，只更新原现场的费用标记，重试由调用方决定。
            if (failure.UnconfirmedCost() && checkpoints != null) {
                RunState state = checkpoints.Load();
                if (state != null && state.started() && state.phase() == RunState.Phase.CALL_MODEL
                        && !state.unconfirmedCost()) {
                    checkpoints.Save(state.WithUnconfirmedCost());
                }
            }
            throw failure;
        }
    }

    /** 只允许加载本任务 sessionId 对应的记忆。 */
    @Override
    public SessionMemory LoadMemory(String sessionId) {
        if (!request.sessionId().equals(sessionId)) {
            throw new IllegalArgumentException("会话不匹配。");
        }
        return memory;
    }

    /** 仅提供 sessionId 从指定压缩位置 compressedThrough 起的问答。 */
    @Override
    public List<ConversationTurn> LoadRecent(String sessionId, long compressedThrough) {
        if (!request.sessionId().equals(sessionId) || compressedThrough != memory.compressedThrough()) {
            throw new IllegalArgumentException("会话位置不匹配。");
        }
        return recent;
    }

    /** 会话 sessionId 的记忆 sessionMemory 和问答 completedTurn 只能由应用提交。 */
    @Override
    public void Save(String sessionId, SessionMemory sessionMemory, CompletedTurn completedTurn) {
        throw new UnsupportedOperationException("执行器无权提交会话。");
    }
}
