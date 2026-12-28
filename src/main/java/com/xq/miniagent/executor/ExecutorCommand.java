package com.xq.miniagent.executor;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.xq.miniagent.agent.AgentResult;
import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.model.OpenAiChatModel;
import com.xq.miniagent.session.SessionMemory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.io.PrintStream;

/** 一次进程只接收一项任务。保留最新的内存检查点，出错时只报告错误类型与执行位置。 */
public final class ExecutorCommand implements CheckpointStore {

    private RunState latest;

    /**
     * 执行单任务命令，向输出流写入唯一一个 UTF-8 JSON 对象后刷新，保留输出流的所有权。
     * @param args 仅接受单个 --executor 参数
     * @param input 仅包含一个任务的输入流，交给 JSON 读取器消费
     * @param output 启动方保留的协议输出流，须与日志流分离
     * @return 成功为 0，输入无效或任务失败为 1
     */
    public static int Run(String[] args, InputStream input, PrintStream output) {
        ObjectMapper mapper = new ObjectMapper();
        ExecutorCommand checkpoints = new ExecutorCommand();
        ExecutorTask task = null;
        byte[] response;
        int exitCode;
        try {
            task = readTask(args, input, mapper);
            Success success = checkpoints.execute(task, mapper);
            response = mapper.writeValueAsBytes(success);
            exitCode = 0;
        } catch (RuntimeException exception) {
            // 边界只允许传递错误类型，异常消息可能含原始 JSON、工具参数或认证信息。
            String taskId = task == null ? null : task.taskId();
            String error = exception.getClass().getSimpleName();
            response = mapper.writeValueAsBytes(checkpoints.failure(taskId, error));
            exitCode = 1;
        }
        output.writeBytes(response);
        output.flush();
        return exitCode;
    }

    /** 返回这次任务最近的现场，尚未登记任何操作时返回 null。 */
    @Override
    public RunState Load() {
        return latest;
    }

    /** 每次外部操作前后用 state 更新内存现场，同一尝试可以补记未确认费用。 */
    @Override
    public void Save(RunState state) {
        latest = state;
    }

    private static ExecutorTask readTask(String[] args, InputStream input, ObjectMapper mapper) {
        if (args.length != 1 || !"--executor".equals(args[0])) {
            throw new IllegalArgumentException("仅允许单个 --executor 参数。");
        }
        return mapper.readerFor(ExecutorTask.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .readValue(input);
    }

    /** 模型与 MCP 地址仅来自启动方，任务不得提供应用密钥或改变服务地址。 */
    private Success execute(ExecutorTask task, ObjectMapper mapper) {
        String modelUrl = System.getenv().getOrDefault("EXECUTOR_MODEL_URL", "");
        String modelName = System.getenv().getOrDefault("EXECUTOR_MODEL_NAME", "");
        try (OpenAiChatModel model = OpenAiChatModel.ForExecutor(mapper, modelUrl, modelName)) {
            RunState state = task.Execute(model, System.getenv("EXECUTOR_MCP_URL"), mapper, this);
            return new Success(task.taskId(), state.phase().name(), state.unconfirmedCost(),
                    state.Result(task.traceId()), state.context().memory());
        }
    }

    /** 已解析但未登记操作的任务保留任务编号，尚未完成解析时连编号也不回显。 */
    private Failure failure(String taskId, String error) {
        if (latest == null) {
            return new Failure(taskId, error, "PREPARE", null, null);
        }
        return new Failure(taskId, error, latest.phase().name(), latest.step(), latest.round());
    }

    /** 成功响应含任务位置、可能额外计费的标记、最终回答和待提交记忆。 */
    @JsonPropertyOrder({"taskId", "phase", "unconfirmedCost", "result", "memory"})
    private record Success(String taskId, String phase, boolean unconfirmedCost,
                           AgentResult result, SessionMemory memory) {
    }

    /** 失败响应省略未知的任务编号、步骤和轮次，禁止携带部分结果或记忆。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonPropertyOrder({"taskId", "error", "phase", "step", "round"})
    private record Failure(String taskId, String error, String phase, Integer step, Integer round) {
    }
}
