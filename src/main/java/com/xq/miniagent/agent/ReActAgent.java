package com.xq.miniagent.agent;

import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.session.CompletedTurn;
import com.xq.miniagent.session.ConversationContext;
import com.xq.miniagent.session.ConversationTurn;
import com.xq.miniagent.session.SessionMemory;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.RunResourceProvider;
import com.xq.miniagent.tool.RunResources;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.tool.ToolRegistry;
import com.xq.miniagent.tool.ToolResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/** 在同一会话锁内恢复历史、执行任务并提交成功的问答。 */
public final class ReActAgent implements Agent {

    private static final System.Logger logger = System.getLogger(ReActAgent.class.getName());
    private static final int maxRounds = 8;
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

    /** 校验 agentRequest，用 traceId 关联本次执行，在会话提交成功后返回结果。 */
    @Override
    public AgentResult Run(AgentRequest agentRequest, String traceId) {
        String sessionId = agentRequest.sessionId();
        if (sessionId == null || !sessionId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("sessionId 需为 1 至 64 位字母、数字、下划线或连字符。");
        }
        if (agentRequest.message() == null || agentRequest.message().isBlank()) {
            throw new IllegalArgumentException("message 不能为空。");
        }
        int lockIndex = Math.floorMod(sessionId.hashCode(), sessionLocks.length);
        synchronized (sessionLocks[lockIndex]) {
            SessionMemory memory = sessionStore.LoadMemory(sessionId);
            List<ConversationTurn> recent = sessionStore.LoadRecent(sessionId, memory.compressedThrough());
            try (RunResources resources = resourceProvider.Open(sessionId, agentRequest.skill())) {
                ConversationContext context = new ConversationContext(memory, recent, agentRequest.message(),
                        resources.SkillText(), options.contextTokens());
                ToolRegistry tools = new ToolRegistry(resources.Tools());
                AgentResult result = Execute(sessionId, traceId, context, tools);
                CompletedTurn completedTurn = new CompletedTurn(traceId, agentRequest.message(), result.reply(),
                        result.steps(), result.inputTokens(), result.outputTokens(), result.estimated(), result.cost());
                sessionStore.Save(sessionId, context.Memory(), completedTurn);
                return result;
            }
        }
    }

    /**
     * 根据模型回复交替调用工具和模型。
     * @param sessionId 会话标识
     * @param traceId 本次任务编号
     * @param context 本次任务的对话和记忆
     * @param tools 本次可用的工具表
     * @return 最终答复和所有模型轮次的累计用量
     */
    private AgentResult Execute(String sessionId, String traceId, ConversationContext context, ToolRegistry tools) {
        List<String> steps = new ArrayList<>();
        long inputTokens = 0;
        long outputTokens = 0;
        boolean estimated = false;
        // 最后一次请求撤下工具，只接受最终回答。
        for (int round = 1; round <= maxRounds; round++) {
            List<ToolDefinition> definitions = round == maxRounds ? List.of() : tools.Definitions();
            logger.log(System.Logger.Level.INFO, "traceId={0} round={1} 请求模型", traceId, round);
            ModelReply reply = chatModel.Chat(context.Messages(chatModel, definitions), definitions);
            try {
                inputTokens = Math.addExact(inputTokens, reply.inputTokens());
                outputTokens = Math.addExact(outputTokens, reply.outputTokens());
            } catch (ArithmeticException exception) {
                throw new IllegalStateException("模型累计用量超出支持的范围。", exception);
            }
            estimated = estimated || reply.estimated();
            BigDecimal cost = options.Cost(inputTokens, outputTokens);
            logger.log(System.Logger.Level.INFO,
                    "traceId={0} round={1} inputTokens={2} outputTokens={3} estimated={4} cost={5}",
                    traceId, round, inputTokens, outputTokens, estimated, String.valueOf(cost));
            steps.add("第 " + round + " 轮调用模型");
            List<ToolCall> calls = reply.message().toolCalls();
            if (calls.isEmpty()) {
                return new AgentResult(sessionId, traceId, reply.message().content(), List.copyOf(steps),
                        inputTokens, outputTokens, estimated, cost);
            }
            if (round == maxRounds) {
                throw new IllegalStateException("已达到 8 轮模型调用上限，模型仍要求使用工具。");
            }
            context.AddAssistant(reply.message());
            // 一条助手消息可要求多次调用，每次都按原始编号回传结果。
            for (ToolCall call : calls) {
                ToolResult result = tools.Execute(call);
                String status = result.success() ? "成功" : "失败";
                String name = tools.DisplayName(call.name());
                steps.add("工具 " + name + " " + status);
                logger.log(System.Logger.Level.INFO, "traceId={0} round={1} tool={2} status={3}",
                        traceId, round, name, status);
                context.AddToolResult(result.callId(), result.content());
            }
        }
        throw new IllegalStateException("模型未返回最终回答。");
    }
}
