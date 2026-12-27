package com.xq.miniagent.agent;

import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.model.TemporaryModelFailure;
import com.xq.miniagent.session.CompletedTurn;
import com.xq.miniagent.session.ConversationTurn;
import com.xq.miniagent.session.SessionMemory;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.Tool;
import com.xq.miniagent.tool.RunResourceProvider;
import com.xq.miniagent.tool.RunResources;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolExecutionContext;
import com.xq.miniagent.tool.ToolRetrySafety;
import com.xq.miniagent.tool.UnknownToolOutcome;
import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.tool.ToolFailure;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 以普通 Java 调用方的方式验证 Agent.Run，无需 Web、数据库或模型服务。 */
class AgentRunTest {

    private final ScriptedModel model = new ScriptedModel();
    private final MemoryStore store = new MemoryStore();
    private final TestResources resources = new TestResources();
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
        EchoTool tool = new EchoTool();
        tool.name = "note.read";
        resources.tools = List.of(tool);
        List<ToolCall> calls = List.of(new ToolCall("a", "note.read", "{\"v\":1}"),
                new ToolCall("b", "note.read", "{}"));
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
        assertEquals("工具 note.read 成功", result.steps().get(1));
        assertEquals(1, store.turns.size());
    }

    /** 多个结果各自不长但合计超过预算时，截短正文后仍可按编号继续问答。 */
    @Test
    void FitsMultipleToolResultsWithoutLosingIdsOrArguments() {
        resources.tools = List.of(new EchoTool());
        String arguments = "{\"v\":\"" + "字".repeat(190) + "\"}";
        List<ToolCall> calls = new ArrayList<>();
        // 合计体积超过本次任务的预算，原始调用参数仍然必须全部保留。
        for (int index = 0; index < 4; index++) {
            calls.add(new ToolCall("call-" + index, "echo", arguments));
        }
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, calls, null), 10, 1, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "已处理"), 10, 1, false));
        AgentResult result = agent.Run(new AgentRequest("study", "处理四次", null), "truncate");
        assertEquals("已处理", result.reply());
        assertTrue(model.EstimateInput(model.input, model.available) <= 2048);
        assertEquals(calls, model.input.get(2).toolCalls());
        assertTrue(model.input.toString().contains("工具结果已截短"));
        // 短结果也必须留在原来的调用后面。
        for (int index = 0; index < calls.size(); index++) {
            assertEquals(calls.get(index).id(), model.input.get(index + 3).toolCallId());
        }
    }

    /** 单份工具结果占用超过四分之一预算时，只要总量能容纳就保留全文。 */
    @Test
    void KeepsFullToolOutputWhenTheWholeRequestFits() {
        resources.tools = List.of(new EchoTool());
        String arguments = "{\"v\":\"" + "字".repeat(530) + "\"}";
        ToolCall call = new ToolCall("only", "echo", arguments);
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, List.of(call), null), 10, 1, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "已处理"), 10, 1, false));
        agent.Run(new AgentRequest("study", "回显", null), "keep");
        assertEquals(ChatMessage.ToolOutput("only", arguments), model.input.getLast());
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

    /** 调低预算后，旧记忆也必须满足新上限。拒绝本次任务时保留已有数据。 */
    @Test
    void ChecksRestoredMemoryAgainstTheCurrentBudget() {
        String note = "字".repeat(300);
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "已记住"), 10, 1, false));
        agent.Run(new AgentRequest("study", "记住：" + note, null), "remember");
        Agent smaller = new ReActAgent(model, store, resources, new AgentOptions(1024, null, null));
        try {
            smaller.Run(new AgentRequest("study", "继续", null), "continue");
            fail("应拒绝超出当前记忆上限的请求");
        } catch (IllegalArgumentException exception) {
            assertTrue(exception.getMessage().contains("长期记忆"));
        }
        assertEquals(note, store.memory.longMemory());
        assertEquals(1, store.turns.size());
    }

    /** 工具内部的未预期异常应该中断任务，禁止将内部消息反馈给模型。 */
    @Test
    void AbortsOnUnexpectedToolError() {
        resources.tools = List.of(new EchoTool());
        ToolCall call = new ToolCall("a", "echo", "{\"error\":true}");
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, List.of(call), null), 15, 2, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "不应继续"), 20, 1, false));
        try {
            agent.Run(new AgentRequest("study", "执行", null), "bug");
            fail("工具程序异常后不应继续请求模型");
        } catch (RuntimeException exception) {
            assertFalse(exception.getMessage().contains("内部错误"));
        }
        assertEquals(1, resources.closed);
        assertTrue(store.turns.isEmpty());
    }

    /** 两轮合法用量的合计溢出时，禁止把负数和错误费用写入会话。 */
    @Test
    void RejectsOverflowingUsage() {
        resources.tools = List.of(new EchoTool());
        ToolCall call = new ToolCall("a", "echo", "{\"v\":1}");
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, List.of(call), null),
                Long.MAX_VALUE, 1, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "结束"), 1, 1, false));
        try {
            agent.Run(new AgentRequest("study", "执行", null), "overflow");
            fail("不应保存溢出后的费用");
        } catch (IllegalStateException exception) {
            assertTrue(exception.getMessage().contains("用量"));
        }
        assertTrue(store.turns.isEmpty());
        assertEquals(1, resources.closed);
    }

    /** 两项结果已落盘后换执行器，只运行第三项。最终检查点可以反复取回且不提交问答。 */
    @Test
    void ResumesBetweenToolCallsAndReturnsAnUncommittedTurn() {
        EchoTool tool = new EchoTool();
        resources.tools = List.of(tool);
        List<ToolCall> calls = List.of(new ToolCall("a", "echo", "1"),
                new ToolCall("b", "echo", "2"), new ToolCall("c", "echo", "3"));
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, calls, null), 24, 5, true));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "完成"), 16, 3, false));
        AgentRequest request = new AgentRequest("study", "记住：任务", null);
        MemoryCheckpoint checkpoint = new MemoryCheckpoint();
        AgentOptions options = new AgentOptions(2048, null, null);
        try {
            new ReActAgent(model, store, resources, options).Resume(request, "task", checkpoint);
            fail("应暂停在第二个工具之后");
        } catch (InterruptedRun expected) {
            assertEquals(2, tool.executed);
            assertEquals(1, resources.closed);
        }
        ReActAgent replacement = new ReActAgent(model, store, resources, options);
        RunState state = replacement.Resume(request, "task", checkpoint);
        assertEquals("完成", state.Result().reply());
        assertEquals("任务", state.context().memory().longMemory());
        assertEquals(40, state.Result().inputTokens());
        assertEquals(8, state.Result().outputTokens());
        assertTrue(state.Result().estimated());
        assertEquals(List.of(ChatMessage.ToolOutput("a", "1"), ChatMessage.ToolOutput("b", "2"),
                ChatMessage.ToolOutput("c", "3")), model.input.subList(model.input.size() - 3, model.input.size()));
        assertEquals(state, replacement.Resume(request, "task", checkpoint));
        assertEquals(3, tool.executed);
        assertEquals(2, resources.closed);
        assertTrue(store.turns.isEmpty());
    }

    /** 同一脚本跑到第八轮，比较中断和连续运行的完整返回值与最后输入。 */
    @Test
    void PreservesFinalRoundLimitAcrossRestarts() {
        resources.tools = List.of(new EchoTool());
        List<ModelReply> script = new ArrayList<>();
        // 每轮复用同一个编号，参数按轮次变化。
        for (int round = 1; round <= 7; round++) {
            ToolCall call = new ToolCall("a", "echo", Integer.toString(round));
            script.add(new ModelReply(new ChatMessage("assistant", null, List.of(call), null), 12, 3, false));
        }
        script.add(new ModelReply(ChatMessage.Text("assistant", "完成"), 9, 1, true));
        AgentRequest request = new AgentRequest("study", "执行", null);
        AgentOptions options = new AgentOptions(8192, BigDecimal.ONE, BigDecimal.TEN);
        MemoryCheckpoint checkpoint = new MemoryCheckpoint();
        model.replies.addAll(script);
        try {
            new ReActAgent(model, store, resources, options).Resume(request, "limit", checkpoint);
            fail("应暂停");
        } catch (InterruptedRun expected) {
            assertEquals(6, model.replies.size());
        }
        ReActAgent replacement = new ReActAgent(model, store, resources, options);
        AgentResult resumed = replacement.Resume(request, "limit", checkpoint).Result();
        assertTrue(model.available.isEmpty());
        List<ChatMessage> resumedInput = model.input;
        model.replies.addAll(script);
        assertEquals(resumed, replacement.Run(request, "limit"));
        assertEquals(resumedInput, model.input);
        assertEquals(1, store.turns.size());
    }

    /** 独立执行器中断后复用前两项工具结果，累计用量与调用编号都保持原值。 */
    @Test
    void ResumesSingleTaskFromMemory() {
        AgentRequest request = new AgentRequest("study", "继续", null);
        var task = new com.xq.miniagent.executor.ExecutorTask("one", "trace", request, null, null, null,
                null, java.util.Set.of("current_time"), null);
        var mapper = new tools.jackson.databind.ObjectMapper();
        List<ToolCall> calls = List.of(new ToolCall("a", "current_time", "{}"),
                new ToolCall("b", "current_time", "{}"), new ToolCall("c", "current_time", "{}"));
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, calls, null), 12, 2, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "结束"), 15, 1, false));
        MemoryCheckpoint checkpoint = new MemoryCheckpoint();
        try {
            task.Execute(model, "", mapper, checkpoint);
            fail("应在第二个工具结果后中断");
        } catch (InterruptedRun expected) {
            assertEquals(4, checkpoint.saved.step());
        }
        var before = checkpoint.saved.context().current();
        RunState finished = task.Execute(model, "", mapper, checkpoint);
        assertEquals(27, finished.inputTokens());
        assertEquals(3, finished.outputTokens());
        assertEquals(before.get(before.size() - 2), model.input.get(model.input.size() - 3));
        assertEquals(before.getLast(), model.input.get(model.input.size() - 2));
        assertEquals("c", model.input.getLast().toolCallId());
        assertEquals(finished, task.Execute(model, "", mapper, checkpoint));
    }

    /** 内存检查点保留超时的计费风险，明确未计费的限流不增加风险，恢复时只累计成功回复。 */
    @Test
    void KeepsUnconfirmedCostAcrossExecutorRetries() {
        AgentRequest request = new AgentRequest("study", "继续", null);
        var task = new com.xq.miniagent.executor.ExecutorTask("retry", "trace", request, null, null, null,
                null, null, null);
        var mapper = new tools.jackson.databind.ObjectMapper();
        MemoryCheckpoint checkpoint = new MemoryCheckpoint();
        int attempt = 0;
        // 依次模拟限流、超时、再次限流，核对标记只会由未确认费用置位。
        for (boolean unconfirmedCost : List.of(false, true, false)) {
            attempt++;
            model.failure = new TemporaryModelFailure("临时故障", unconfirmedCost);
            try {
                task.Execute(model, "", mapper, checkpoint);
                fail("本次尝试应该中断");
            } catch (TemporaryModelFailure failure) {
                assertSame(model.failure, failure);
            }
            RunState state = checkpoint.Load();
            assertEquals(1, state.round());
            assertEquals(1, state.step());
            assertEquals(attempt, state.attempt());
            assertEquals(attempt >= 2, state.unconfirmedCost());
        }
        model.failure = null;
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "结束"), 23, 5, false));
        RunState finished = task.Execute(model, "", mapper, checkpoint);
        assertTrue(finished.unconfirmedCost());
        assertEquals(23, finished.inputTokens());
        assertEquals(5, finished.outputTokens());
        assertFalse(finished.estimated());
        assertEquals(finished, task.Execute(model, "", mapper, checkpoint));
    }

    /** 在指定步骤模拟进程中断。 */
    private static final class InterruptedRun extends RuntimeException {
    }

    /** 保存最新现场，第三步结束时中断一次。 */
    private static final class MemoryCheckpoint implements CheckpointStore {
        RunState saved;
        boolean interrupt = true;

        /** 返回上一次已提交的现场。 */
        public RunState Load() {
            return saved;
        }

        /** 保存 state 并模拟应用在第三步后退出。 */
        public void Save(RunState state) {
            saved = state;
            if (interrupt && state.step() == 4 && !state.started()) {
                throw new InterruptedRun();
            }
        }
    }

    /** 测试中由调用者登记的工具，模拟成功、参数错误和内部错误。 */
    private static final class EchoTool implements Tool {
        int executed;
        String name = "echo";
        String condition;
        final List<ToolExecutionContext> attempts = new ArrayList<>();

        /** 用 condition 模拟远端认可的去重条件。 */
        @Override
        public ToolRetrySafety RetrySafety() {
            return condition == null ? ToolRetrySafety.UNKNOWN : ToolRetrySafety.IDEMPOTENT;
        }

        /** 返回当前有效的去重条件。 */
        @Override
        public String IdempotencyCondition() {
            return condition;
        }

        /** 记录 context，并模拟首次执行 argumentsJson 时响应丢失。 */
        @Override
        public String Execute(String argumentsJson, ToolExecutionContext context) {
            attempts.add(context);
            if (condition != null && attempts.size() == 1) {
                throw new UnknownToolOutcome();
            }
            return Execute(argumentsJson);
        }

        /** 返回测试工具定义。 */
        @Override
        public ToolDefinition Definition() {
            return new ToolDefinition(name, "回显", "{\"type\":\"object\"}");
        }

        /** 返回 argumentsJson，空对象时报告缺少参数。 */
        @Override
        public String Execute(String argumentsJson) {
            executed++;
            if ("{\"error\":true}".equals(argumentsJson)) {
                throw new IllegalStateException("内部错误");
            }
            if ("{}".equals(argumentsJson)) {
                throw new ToolFailure("缺少参数");
            }
            return argumentsJson;
        }
    }

    /** 本地模型逐次返回给定回复，保留最后收到的消息。 */
    private static final class ScriptedModel implements ChatModel {
        final List<ModelReply> replies = new ArrayList<>();
        List<ChatMessage> input;
        List<ToolDefinition> available;
        TemporaryModelFailure failure;

        /** 保存模型收到的 messages 和可用工具 definitions，返回下一条预设回复。 */
        @Override
        public ModelReply Chat(List<ChatMessage> messages, List<ToolDefinition> definitions) {
            input = List.copyOf(messages);
            available = definitions;
            if (failure != null) {
                throw failure;
            }
            return replies.removeFirst();
        }

        /** 按 messages 和 definitions 的文本长度估算输入，便于构造超预算的任务。 */
        @Override
        public long EstimateInput(List<ChatMessage> messages, List<ToolDefinition> definitions) {
            return messages.toString().length() + definitions.toString().length();
        }
    }

    /** 单个测试会话的内存存储。 */
    private static final class MemoryStore implements SessionStore {
        SessionMemory memory = new SessionMemory("", "", 0);
        final List<ConversationTurn> turns = new ArrayList<>();

        /** 测试只使用一个 sessionId，返回该会话的记忆。 */
        @Override
        public SessionMemory LoadMemory(String sessionId) {
            return memory;
        }

        /** 对唯一的 sessionId，返回压缩位置 compressedThrough 之后的问答。 */
        @Override
        public List<ConversationTurn> LoadRecent(String sessionId, long compressedThrough) {
            return turns.subList((int) compressedThrough, turns.size());
        }

        /** 为唯一的 sessionId 一起保存 sessionMemory 和 completedTurn 中的问答。 */
        @Override
        public void Save(String sessionId, SessionMemory sessionMemory, CompletedTurn completedTurn) {
            memory = sessionMemory;
            turns.add(new ConversationTurn(turns.size() + 1, completedTurn.question(), completedTurn.answer()));
        }
    }

    /** 为单线程测试提供可替换工具，记录资源是否已关闭。 */
    private static final class TestResources implements RunResourceProvider, RunResources {
        int closed;
        List<Tool> tools = List.of();

        /** 单会话测试不区分 sessionId，也不加载 skill，始终返回这组测试资源。 */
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

    /** 只有原条件仍成立时才重试。同参数的新操作使用新编号。 */
    @Test
    void ReusesOnlyTheOriginalOperation() {
        EchoTool tool = new EchoTool();
        tool.condition = "guarantee-1";
        resources.tools = List.of(tool);
        List<ToolCall> calls = List.of(new ToolCall("a", "echo", "same"), new ToolCall("b", "echo", "same"));
        model.replies.add(new ModelReply(new ChatMessage("assistant", null, calls, null), 1, 1, false));
        model.replies.add(new ModelReply(ChatMessage.Text("assistant", "完成"), 2, 1, false));
        MemoryCheckpoint checkpoint = new MemoryCheckpoint();
        checkpoint.interrupt = false;
        ReActAgent runner = new ReActAgent(model, store, resources, new AgentOptions(2048, null, null));
        AgentRequest request = new AgentRequest("study", "执行", null);
        try {
            runner.Resume(request, "op", checkpoint);
            fail("应暂停");
        } catch (UnknownToolOutcome expected) {
            assertEquals(tool.attempts.getFirst().operationId(), checkpoint.saved.operationId());
        }
        tool.condition = "guarantee-2";
        try {
            runner.Resume(request, "op", checkpoint);
            fail("条件已失效");
        } catch (UnknownToolOutcome expected) {
            assertEquals(1, tool.attempts.size());
        }
        tool.condition = "guarantee-1";
        runner.Resume(request, "op", checkpoint);
        assertEquals(3, tool.attempts.size());
        ToolExecutionContext first = tool.attempts.getFirst();
        assertEquals(new ToolExecutionContext("op", 1, "a", first.operationId(), 2), tool.attempts.get(1));
        assertNotEquals(first.operationId(), tool.attempts.getLast().operationId());
    }
}
