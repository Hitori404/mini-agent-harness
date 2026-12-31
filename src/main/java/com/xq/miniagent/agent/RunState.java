package com.xq.miniagent.agent;

import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.session.CompletedTurn;
import com.xq.miniagent.session.ContextSnapshot;
import com.xq.miniagent.session.ConversationContext;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.tool.ToolExecutionContext;
import com.xq.miniagent.tool.ToolIdentity;
import com.xq.miniagent.tool.ToolRegistry;
import com.xq.miniagent.tool.ToolResult;
import lombok.AccessLevel;
import lombok.Builder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * taskId 标识请求 request，options 保存输入预算和单价，phase、round 标记阶段和轮次。
 * step 从 1 开始，started 表示已登记尝试 attempt 但尚无结果，operationId 在工具重试期间保持不变。
 * context 保留可继续压缩的历史和消息，input 保存实际模型输入。reply 与 nextTool 确定待执行调用。
 * definitions 与 identities 固定模型定义与执行身份，toolResult 保存刚取得的结果，steps 是已完成步骤。
 * inputTokens、outputTokens 和 estimated 累计已收到的回复，unconfirmedCost 标记可能额外计费。
 * 构造器和字段顺序沿用已持久化的检查点协议。内部按名称更新变化字段，调用方只能取得不可变快照。
 */
@Builder(toBuilder = true, access = AccessLevel.PRIVATE)
public record RunState(String taskId, AgentRequest request, AgentOptions options, Phase phase,
                       int round, int step, boolean started, int attempt, String operationId, ContextSnapshot context,
                       List<ChatMessage> input, List<ToolDefinition> definitions, Map<String, ToolIdentity> identities,
                       ModelReply reply, int nextTool, ToolResult toolResult, List<String> steps,
                       long inputTokens, long outputTokens, boolean estimated, boolean unconfirmedCost) {

    static final int MAX_MODEL_ROUNDS = 8;

    /** 仅显式启用新协议时使用消息预算，旧检查点固定八轮。 */
    public int roundLimit() {
        return request.options() == null ? MAX_MODEL_ROUNDS : request.options().budget().rounds();
    }

    /** 准备资源之后可暂停的三个位置。 */
    public enum Phase {
        /** 等待调用模型或恢复同一轮模型尝试。 */
        CALL_MODEL,
        /** 依次执行已收到的工具调用，按原始调用编号配对结果。 */
        EXECUTE_TOOL,
        /** 已收到最终回答，交由调用方原子提交问答和记忆。 */
        FINISH
    }

    /** 固定消息、工具目录及步骤顺序。 */
    public RunState {
        input = List.copyOf(input);
        definitions = List.copyOf(definitions);
        identities = Map.copyOf(identities);
        steps = List.copyOf(steps);
    }

    /** 用请求 request、任务 taskId、配置 options、初始现场 context、工具 definitions 和原始身份 identities 建立第一轮。 */
    static RunState initial(AgentRequest request, String taskId, AgentOptions options,
                            ContextSnapshot context, List<ToolDefinition> definitions,
                            Map<String, ToolIdentity> identities) {
        // 步骤和轮次从 1 开始，尚未登记尝试，也没有模型回复、工具结果或累计用量。
        return builder()
                .taskId(taskId)
                .request(request)
                .options(options)
                .phase(Phase.CALL_MODEL)
                .round(1)
                .step(1)
                .context(context)
                .input(List.of())
                .definitions(definitions)
                .identities(identities)
                .steps(List.of())
                .build();
    }

    /** 新工作台每轮只在已选且仍有效的目录中按输入余量缩减定义，登记过的重试保持原输入。 */
    RunState narrow(ToolRegistry registry, ChatModel model) {
        if (request.options() == null || phase != Phase.CALL_MODEL || started || round >= roundLimit()) {
            return this;
        }
        List<ToolDefinition> selected = new ArrayList<>();
        long allowance = options.contextTokens() / 2;
        for (ToolDefinition definition : definitions) {
            ToolIdentity identity = identities.get(definition.name());
            if (identity == null || !registry.matchesApproval(identity)) {
                continue;
            }
            long cost = model.EstimateInput(List.of(), List.of(definition));
            if (cost <= allowance) {
                selected.add(definition);
                allowance -= cost;
            }
        }
        return selected.equals(definitions) ? this : toBuilder().definitions(List.copyOf(selected)).build();
    }

    /** 返回本轮可见定义。最后一轮只接受文本。 */
    public List<ToolDefinition> AvailableTools() {
        return round >= roundLimit() ? List.of() : definitions;
    }

    /** 仅在执行工具阶段读取下一项调用，调用顺序由模型回复固定。 */
    public ToolCall Call() {
        return reply.message().toolCalls().get(nextTool);
    }

    /** 保存组装后的现场 snapshot 以及本轮将发出的消息 messages。 */
    RunState begin(ContextSnapshot snapshot, List<ChatMessage> messages) {
        // 重试只增加尝试编号，操作编号固定在同一个任务和步骤上。
        String operation = phase == Phase.EXECUTE_TOOL ? taskId + "-" + step : null;
        return toBuilder()
                .started(true)
                .attempt(attempt + 1)
                .operationId(operation)
                .context(snapshot)
                .input(messages)
                .toolResult(null)
                .build();
    }

    /** 将模型回复 response 加入本次对话 conversation，决定执行工具或等待提交问答。 */
    RunState afterModel(ModelReply response, ConversationContext conversation) {
        Phase next = response.message().toolCalls().isEmpty() ? Phase.FINISH : Phase.EXECUTE_TOOL;
        conversation.AddAssistant(response.message());
        try {
            return completeStep(next, conversation.Snapshot(), "第 " + round + " 轮调用模型")
                    .reply(response)
                    .nextTool(0)
                    .toolResult(null)
                    .inputTokens(Math.addExact(inputTokens, response.inputTokens()))
                    .outputTokens(Math.addExact(outputTokens, response.outputTokens()))
                    .estimated(estimated || response.estimated())
                    .build();
        } catch (ArithmeticException exception) {
            throw new IllegalStateException("模型累计用量超出支持的范围。", exception);
        }
    }

    /**
     * 将工具结果按原编号配对，最后一项完成才进入下一模型轮次。
     * @param result 已执行或经人工核实的工具结果
     * @param name 可安全显示的工具名
     * @return 已记录结果的下一检查点
     * @throws IllegalStateException 结果与当前工具调用的编号不匹配
     */
    public RunState AfterTool(ToolResult result, String name) {
        if (!Call().id().equals(result.callId())) {
            throw new IllegalStateException("工具结果与当前调用不匹配。");
        }
        ConversationContext conversation = new ConversationContext(context);
        conversation.AddToolResult(result.callId(), result.content());
        boolean last = nextTool + 1 == reply.message().toolCalls().size();
        Phase next = last ? Phase.CALL_MODEL : Phase.EXECUTE_TOOL;
        String description = "工具 " + name + (result.success() ? " 成功" : " 失败");
        return completeStep(next, conversation.Snapshot(), description)
                .round(last ? round + 1 : round)
                .nextTool(nextTool + 1)
                .toolResult(result)
                .build();
    }

    /** 使用任务编号生成直接调用的最终回答和用量，尚未完成时抛出 {@link IllegalStateException}。 */
    public AgentResult Result() {
        return Result(taskId);
    }

    /**
     * 对持久化任务使用首次受理的 traceId，避免将任务编号误写成请求编号。
     * @param traceId 生成本次结果时沿用的受理编号
     * @return 包含已知用量和可选费用的最终回答
     * @throws IllegalStateException 任务尚未完成
     */
    public AgentResult Result(String traceId) {
        if (phase != Phase.FINISH) {
            throw new IllegalStateException("任务尚未到达最终提交阶段。");
        }
        return new AgentResult(request.sessionId(), traceId, reply.message().content(), steps,
                inputTokens, outputTokens, estimated, options.Cost(inputTokens, outputTokens));
    }

    /** 使用首次受理的 traceId 生成待提交问答。 */
    public CompletedTurn Turn(String traceId) {
        AgentResult result = Result(traceId);
        return new CompletedTurn(traceId, request.message(), result.reply(), steps, inputTokens,
                outputTokens, estimated, result.cost());
    }

    /** 沿用原调用位置与用量，对可能已计费的模型尝试保留不确定标记。 */
    public RunState WithUnconfirmedCost() {
        return toBuilder().unconfirmedCost(true).build();
    }

    /** 返回本次尝试实际传递给工具的执行信息。 */
    public ToolExecutionContext ExecutionContext() {
        return new ToolExecutionContext(taskId, round, Call().id(), operationId, attempt);
    }

    /** 人工确认旧操作未执行后，保留操作和尝试编号，从原位置重新登记。 */
    public RunState ApprovedRetry() {
        return toBuilder().started(false).build();
    }

    /** 取得当前调用在任务开始时绑定的工具身份。 */
    public ToolIdentity CurrentIdentity() {
        return identities.get(Call().name());
    }

    /** 步骤结束后清除本次尝试的位置和实际输入，保留目录、累计费用及先前已提交的现场。 */
    private RunStateBuilder completeStep(Phase next, ContextSnapshot snapshot, String description) {
        List<String> history = new ArrayList<>(steps);
        history.add(description);
        return toBuilder()
                .phase(next)
                .step(step + 1)
                .started(false)
                .attempt(0)
                .operationId(null)
                .context(snapshot)
                .input(List.of())
                .steps(history);
    }
}
