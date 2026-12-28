package com.xq.miniagent.executor;

import com.xq.miniagent.agent.AgentOptions;
import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.ReActAgent;
import com.xq.miniagent.agent.ResumableAgent;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.common.logging.TraceContext;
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
import java.util.regex.Pattern;

/**
 * 单任务执行器收到的授权范围和只读会话快照。
 * @param taskId 由 1 至 48 个字母、数字、下划线或连字符组成的任务编号
 * @param traceId 非空白的受理请求编号
 * @param request 要执行的原始请求
 * @param options 可选预算和单价，未提供时使用 8192 Token 且不计算费用
 * @param memory 已提交的记忆，未提供时使用空记忆
 * @param recent 从压缩位置之后开始的有序问答，未提供时为空
 * @param skillText 仅在指定技能时提供，UTF-8 编码不超过 16 KiB
 * @param tools 启动方允许的本地工具名，未提供时禁用本地工具
 * @param mcpTools 启动方核准的远程工具定义，未提供时禁用远程工具
 */
public record ExecutorTask(String taskId, String traceId, AgentRequest request, AgentOptions options,
                           SessionMemory memory, List<ConversationTurn> recent, String skillText,
                           Set<String> tools, List<ToolDefinition> mcpTools) implements SessionStore {

    private static final Pattern TASK_ID = Pattern.compile("[A-Za-z0-9_-]{1,48}");
    private static final int DEFAULT_CONTEXT_TOKENS = 8192;
    private static final int MAX_SKILL_BYTES = 16 * 1024;

    /**
     * 校验任务标识、请求和技能正文，复制问答及授权清单，防止调用方在执行期间修改。
     * @throws IllegalArgumentException 请求或编号无效、技能正文与请求不符或正文超过大小限制
     */
    public ExecutorTask {
        if (taskId == null || !TASK_ID.matcher(taskId).matches() || traceId == null || traceId.isBlank()
                || request == null) {
            throw new IllegalArgumentException("任务输入不完整。");
        }
        request.Validate();
        options = options == null ? new AgentOptions(DEFAULT_CONTEXT_TOKENS, null, null) : options;
        memory = memory == null ? new SessionMemory("", "", 0) : memory;
        recent = recent == null ? List.of() : List.copyOf(recent);
        tools = tools == null ? Set.of() : Set.copyOf(tools);
        mcpTools = mcpTools == null ? List.of() : List.copyOf(mcpTools);
        skillText = skillText == null ? "" : skillText;
        boolean hasSkill = request.skill() != null && !request.skill().isBlank();
        boolean hasText = !skillText.isEmpty();
        if (hasSkill != hasText || skillText.getBytes(StandardCharsets.UTF_8).length > MAX_SKILL_BYTES) {
            throw new IllegalArgumentException("技能正文无效。");
        }
    }

    /**
     * 执行或恢复本任务，只返回最终现场，不提交会话。
     * @param model 由调用方管理生命周期的模型
     * @param mcpUrl 受信任的 MCP 地址，未授权远程工具时可为空
     * @param mapper 工具协议使用的 JSON 转换器
     * @param checkpoints 仅供本任务使用的检查点存储，传入 null 时不保存现场
     * @return 待提交的最终现场
     * @throws TemporaryModelFailure 请求暂时失败，可能计费时先更新原尝试的费用标记
     * @throws IllegalArgumentException 工具授权或恢复请求无效
     */
    public RunState Execute(ChatModel model, String mcpUrl, ObjectMapper mapper, CheckpointStore checkpoints) {
        try (TraceContext ignored = TraceContext.forTask(traceId, taskId)) {
            ExecutorResources resources = new ExecutorResources(skillText, tools, mcpTools, mcpUrl, mapper);
            ResumableAgent agent = new ReActAgent(model, this, resources, options);
            try {
                return agent.Resume(request, taskId, checkpoints);
            } catch (TemporaryModelFailure failure) {
                recordUnconfirmedCost(failure, checkpoints);
                throw failure;
            }
        }
    }

    /** 独立执行器没有调度器结算失败尝试，只更新原现场的费用标记，重试由调用方决定。 */
    private void recordUnconfirmedCost(TemporaryModelFailure failure, CheckpointStore checkpoints) {
        if (!failure.UnconfirmedCost() || checkpoints == null) {
            return;
        }
        RunState state = checkpoints.Load();
        if (state != null && state.started() && state.phase() == RunState.Phase.CALL_MODEL
                && !state.unconfirmedCost()) {
            checkpoints.Save(state.WithUnconfirmedCost());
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

    /**
     * 会话的记忆和问答只能由应用提交。
     * @throws UnsupportedOperationException 此快照为只读，禁止提交任何会话
     */
    @Override
    public void Save(String sessionId, SessionMemory sessionMemory, CompletedTurn completedTurn) {
        throw new UnsupportedOperationException("执行器无权提交会话。");
    }
}
