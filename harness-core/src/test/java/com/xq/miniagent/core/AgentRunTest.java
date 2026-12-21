package com.xq.miniagent.core;

import com.xq.miniagent.core.model.ChatMessage;
import com.xq.miniagent.core.model.ChatModel;
import com.xq.miniagent.core.model.ModelReply;
import com.xq.miniagent.core.session.CompletedTurn;
import com.xq.miniagent.core.session.ConversationTurn;
import com.xq.miniagent.core.session.SessionMemory;
import com.xq.miniagent.core.session.SessionStore;
import com.xq.miniagent.core.tool.Tool;
import com.xq.miniagent.core.tool.ToolCall;
import com.xq.miniagent.core.tool.ToolDefinition;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 以普通 Java 调用方的方式验证 Agent.Run，无需 Web、数据库或模型服务。 */
class AgentRunTest {

    private final ScriptedModel model = new ScriptedModel();
    private final MemoryStore store = new MemoryStore();
    private final Resources resources = new Resources();
    private final Agent agent = new ReActAgent(model, store, resources,
            new AgentOptions(2048, new BigDecimal("2.5"), BigDecimal.TEN));

    /** 同一会话再次提问时可见上一轮问答和明确要求保留的记忆。 */
    @Test
    void ContinuesConversationWithoutSpring() {
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "好的"), 200, 40, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "Java"), 90, 2, false));
        AgentResult result = agent.Run(new AgentRequest("study", "记住：Java", null), "first");
        assertEquals("好的", result.reply());
        assertEquals(0, new BigDecimal("0.0009").compareTo(result.cost()));
        agent.Run(new AgentRequest("study", "学什么", null), "second");
        assertEquals("本会话的长期记忆\nJava", model.input.get(1).content());
        assertEquals("好的", model.input.get(3).content());
        assertEquals(2, resources.closed);
    }

    /** 一个自定义工具的两次调用独立配对，失败结果也要交回模型。 */
    @Test
    void PairsToolResultsAndAccumulatesUsage() {
        resources.tools = List.of(new EchoTool());
        List<ToolCall> calls = List.of(new ToolCall("a", "echo", "{\"v\":1}"),
                new ToolCall("b", "echo", "{}"));
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, calls, null), 120, 20, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "完成"), 80, 20, true));
        AgentResult result = agent.Run(new AgentRequest("study", "执行两次", null), "task");
        assertEquals("完成", result.reply());
        assertEquals(200, result.inputTokens());
        assertEquals(40, result.outputTokens());
        assertTrue(result.estimated());
        assertEquals(0, new BigDecimal("0.0009").compareTo(result.cost()));
        assertEquals(calls, model.input.get(2).toolCalls());
        assertEquals(ChatMessage.ToolOutput("a", "{\"v\":1}"), model.input.get(3));
        assertEquals("b", model.input.getLast().toolCallId());
        assertTrue(model.input.getLast().content().contains("缺少参数"));
        assertEquals(1, store.turns.size());
    }

    /** 第八轮仍要求工具时停止，释放资源并丢弃本次未提交的记忆。 */
    @Test
    void StopsBeforeExecutingTheEighthRound() {
        EchoTool tool = new EchoTool();
        resources.tools = List.of(tool);
        // 模拟模型持续要求调用工具，最后一轮也没有给出答案。
        for (int round = 1; round <= 8; round++) {
            ToolCall call = new ToolCall("call-" + round, "echo", "{\"v\":1}");
            model.replies.add(new ModelReply(new ChatMessage("assistant", null, List.of(call), null), 12, 3, false));
        }
        Agent largeBudgetAgent = new ReActAgent(model, store, resources, new AgentOptions(8192, null, null));
        try {
            largeBudgetAgent.Run(new AgentRequest("study", "记住：临时", null), "limit");
            fail("未执行模型轮次限制");
        } catch (IllegalStateException exception) {
            assertTrue(exception.getMessage().contains("8"));
        }
        assertTrue(model.available.isEmpty());
        assertEquals(7, tool.executed);
        assertEquals(1, resources.closed);
        assertEquals("", store.memory.longMemory());
        assertTrue(store.turns.isEmpty());
    }

    /** 摘录最早的问答后保留六轮完整历史和显式记忆。 */
    @Test
    void CompressesOldHistoryWithoutLosingLongMemory() {
        // 连续发起八次请求，使最后一次输入需要压缩最早的一轮问答。
        for (int index = 1; index <= 8; index++) {
            String message = index == 1 ? "记住：面试" : "提问" + index;
            model.replies.add(new ModelReply(ChatMessage.Text("assistant", "回答" + index), 10, 1, false));
            agent.Run(new AgentRequest("study", message, null), "history-" + index);
        }
        assertEquals("本会话的长期记忆\n面试", model.input.get(1).content());
        assertTrue(model.input.get(2).content().contains("回答1"));
        assertEquals("提问2", model.input.get(3).content());
        assertEquals("提问8", model.input.getLast().content());
        assertEquals(1, store.memory.compressedThrough());
    }

    /** 测试中由调用者登记的工具，模拟一次成功和一次参数错误。 */
    private static final class EchoTool implements Tool {
        int executed;

        /** 返回测试工具定义。 */
        @Override
        public ToolDefinition Definition() {
            return new ToolDefinition("echo", "回显", "{\"type\":\"object\"}");
        }

        /** 返回 argumentsJson，空对象时报告缺少参数。 */
        @Override
        public String Execute(String argumentsJson) {
            executed++;
            if ("{}".equals(argumentsJson)) {
                throw new IllegalArgumentException("缺少参数");
            }
            return argumentsJson;
        }
    }

    /** 本地模型逐次返回给定回复，保留最后收到的消息。 */
    private static final class ScriptedModel implements ChatModel {
        final List<ModelReply> replies = new ArrayList<>();
        List<ChatMessage> input;
        List<ToolDefinition> available;

        /** 保存本次消息，返回下一条预设回复。 */
        @Override
        public ModelReply Chat(List<ChatMessage> messages, List<ToolDefinition> definitions) {
            input = List.copyOf(messages);
            available = definitions;
            return replies.removeFirst();
        }

        /** 按文本长度估算输入，便于构造超预算的任务。 */
        @Override
        public long EstimateInput(List<ChatMessage> messages, List<ToolDefinition> definitions) {
            return messages.toString().length() + definitions.toString().length();
        }
    }

    /** 单个测试会话的内存存储。 */
    private static final class MemoryStore implements SessionStore {
        SessionMemory memory = new SessionMemory("", "", 0);
        final List<ConversationTurn> turns = new ArrayList<>();

        /** 返回测试会话的记忆。 */
        @Override
        public SessionMemory LoadMemory(String sessionId) {
            return memory;
        }

        /** 按压缩位置返回后续问答。 */
        @Override
        public List<ConversationTurn> LoadRecent(String sessionId, long compressedThrough) {
            return turns.subList((int) compressedThrough, turns.size());
        }

        /** 一起保留本轮记忆和问答。 */
        @Override
        public void Save(String sessionId, SessionMemory sessionMemory, CompletedTurn completedTurn) {
            memory = sessionMemory;
            turns.add(new ConversationTurn(turns.size() + 1, completedTurn.question(), completedTurn.answer()));
        }
    }

    /** 为单线程测试提供可替换工具，记录资源是否已关闭。 */
    private static final class Resources implements RunResourceProvider, RunResources {
        int closed;
        List<Tool> tools = List.of();

        /** 测试会话直接使用这组资源。 */
        @Override
        public RunResources Open(String sessionId, String skill) {
            return this;
        }

        /** 返回空技能说明。 */
        @Override
        public String SkillText() {
            return "";
        }

        /** 返回本次提供的工具。 */
        @Override
        public List<Tool> Tools() {
            return tools;
        }

        /** 每次关闭记录一次。 */
        @Override
        public void close() {
            closed++;
        }
    }
}
