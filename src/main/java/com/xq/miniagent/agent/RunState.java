package com.xq.miniagent.agent;

import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.session.CompletedTurn;
import com.xq.miniagent.session.ContextSnapshot;
import com.xq.miniagent.session.ConversationContext;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.tool.ToolResult;
import com.xq.miniagent.tool.ToolIdentity;
import com.xq.miniagent.tool.ToolExecutionContext;
import java.util.Map;

import java.util.ArrayList;
import java.util.List;

/**
 * taskId 标识请求 request，options 保存输入预算和单价，phase、round 标记阶段和轮次。
 * step 从 1 开始，started 表示已登记尝试 attempt 但尚无结果，operationId 在工具重试期间保持不变。
 * context 保留可继续压缩的历史和消息，input 保存实际模型输入。reply 与 nextTool 确定待执行调用。
 * definitions 与 identities 固定模型定义与执行身份，toolResult 保存刚取得的结果，steps 是已完成步骤。
 * inputTokens、outputTokens 和 estimated 累计已收到的回复，unconfirmedCost 标记可能额外计费。
 */
public record RunState(String taskId, AgentRequest request, AgentOptions options, Phase phase,
                       int round, int step, boolean started, int attempt, String operationId, ContextSnapshot context,
                       List<ChatMessage> input, List<ToolDefinition> definitions, Map<String, ToolIdentity> identities, ModelReply reply,
                       int nextTool, ToolResult toolResult, List<String> steps,
                       long inputTokens, long outputTokens, boolean estimated, boolean unconfirmedCost) {

    /** 准备资源之后可暂停的三个位置。 */
    public enum Phase { CALL_MODEL, EXECUTE_TOOL, FINISH }

    /** 固定消息、工具目录及步骤顺序。 */
    public RunState {
        input = List.copyOf(input);
        definitions = List.copyOf(definitions);
        identities = Map.copyOf(identities);
        steps = List.copyOf(steps);
    }

    /** 用请求 request、任务 taskId、配置 options、初始现场 context、工具 definitions 和原始身份 identities 建立第一轮。 */
    static RunState Initial(AgentRequest request, String taskId, AgentOptions options,
                            ContextSnapshot context, List<ToolDefinition> definitions,
                            Map<String, ToolIdentity> identities) {
        return new RunState(taskId, request, options, Phase.CALL_MODEL, 1, 1, false, 0, null, context,
                List.of(), definitions, identities, null, 0, null, List.of(), 0, 0, false, false);
    }

    /** 返回本轮可见定义。最后一轮只接受文本。 */
    public List<ToolDefinition> AvailableTools() {
        return round == 8 ? List.of() : definitions;
    }

    /** 返回本轮下一个待调用的工具。 */
    public ToolCall Call() {
        return reply.message().toolCalls().get(nextTool);
    }

    /** 保存组装后的现场 snapshot 以及本轮将发出的消息 messages。 */
    RunState Begin(ContextSnapshot snapshot, List<ChatMessage> messages) {
        String operation = phase == Phase.EXECUTE_TOOL ? taskId + "-" + step : null;
        return new RunState(taskId, request, options, phase, round, step, true, attempt + 1, operation, snapshot,
                messages, definitions, identities, reply, nextTool, null, steps, inputTokens, outputTokens, estimated, unconfirmedCost);
    }

    /** 将模型回复 response 加入本次对话 conversation，决定执行工具或等待提交问答。 */
    RunState AfterModel(ModelReply response, ConversationContext conversation) {
        Phase next = Phase.FINISH;
        if (!response.message().toolCalls().isEmpty()) {
            next = Phase.EXECUTE_TOOL;
        }
        conversation.AddAssistant(response.message());
        List<String> history = new ArrayList<>(steps);
        history.add("第 " + round + " 轮调用模型");
        try {
            return new RunState(taskId, request, options, next, round, step + 1, false, 0, null, conversation.Snapshot(),
                    List.of(), definitions, identities, response, 0, null, history, Math.addExact(inputTokens, response.inputTokens()),
                    Math.addExact(outputTokens, response.outputTokens()), estimated || response.estimated(), unconfirmedCost);
        } catch (ArithmeticException exception) {
            throw new IllegalStateException("模型累计用量超出支持的范围。", exception);
        }
    }

    /** 将工具结果 result 按原编号配对，使用安全名称 name 记录步骤，推进调用位置。 */
    public RunState AfterTool(ToolResult result, String name) {
        if (!Call().id().equals(result.callId())) {
            throw new IllegalStateException("工具结果与当前调用不匹配。");
        }
        ConversationContext conversation = new ConversationContext(context);
        conversation.AddToolResult(result.callId(), result.content());
        boolean last = nextTool + 1 == reply.message().toolCalls().size();
        List<String> history = new ArrayList<>(steps);
        history.add("工具 " + name + (result.success() ? " 成功" : " 失败"));
        return new RunState(taskId, request, options, last ? Phase.CALL_MODEL : Phase.EXECUTE_TOOL,
                last ? round + 1 : round, step + 1, false, 0, null, conversation.Snapshot(), List.of(), definitions,
                identities, reply, nextTool + 1, result, history, inputTokens, outputTokens, estimated, unconfirmedCost);
    }

    /** 生成最终回答和用量。 */
    public AgentResult Result() {
        return Result(taskId);
    }

    /** 对持久化任务使用首次受理的 traceId，避免将任务编号误写成请求编号。 */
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
        return new RunState(taskId, request, options, phase, round, step, started, attempt, operationId, context,
                input, definitions, identities, reply, nextTool, toolResult, steps, inputTokens, outputTokens, estimated, true);
    }

    /** 返回本次尝试实际传递给工具的执行信息。 */
    public ToolExecutionContext ExecutionContext() {
        return new ToolExecutionContext(taskId, round, Call().id(), operationId, attempt);
    }

    /** 人工确认旧操作未执行后，保留操作和尝试编号，从原位置重新登记。 */
    public RunState ApprovedRetry() {
        return new RunState(taskId, request, options, phase, round, step, false, attempt, operationId, context,
                input, definitions, identities, reply, nextTool, toolResult, steps, inputTokens, outputTokens,
                estimated, unconfirmedCost);
    }

    /** 取得当前调用在任务开始时绑定的工具身份。 */
    public ToolIdentity CurrentIdentity() {
        return identities.get(Call().name());
    }
}
