package com.xq.miniagent.executor;

import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.model.OpenAiChatModel;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.InputStream;
import java.io.PrintStream;

/** 一次进程只接收一项任务。保留最新的内存检查点，出错时报告执行位置。 */
public final class ExecutorCommand implements CheckpointStore {
    private RunState latest;

    /** 从 input 读取任务，向 output 输出一个 UTF-8 JSON 对象。args 只允许 --executor，返回进程退出码。 */
    public static int Run(String[] args, InputStream input, PrintStream output) {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode response = mapper.createObjectNode();
        ExecutorCommand checkpoints = new ExecutorCommand();
        int exitCode = 0;
        try {
            if (args.length != 1 || !"--executor".equals(args[0])) {
                throw new IllegalArgumentException();
            }
            ExecutorTask task = mapper.readerFor(ExecutorTask.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(input);
            response.put("taskId", task.taskId());
            var model = OpenAiChatModel.ForExecutor(mapper, System.getenv().getOrDefault("EXECUTOR_MODEL_URL", ""),
                    System.getenv().getOrDefault("EXECUTOR_MODEL_NAME", ""));
            RunState state = task.Execute(model, System.getenv("EXECUTOR_MCP_URL"), mapper, checkpoints);
            response.put("phase", state.phase().name()).put("unconfirmedCost", state.unconfirmedCost());
            response.set("result", mapper.valueToTree(state.Result(task.traceId())));
            response.set("memory", mapper.valueToTree(state.context().memory()));
        } catch (RuntimeException exception) {
            exitCode = 1;
            response.put("error", exception.getClass().getSimpleName());
            RunState state = checkpoints.Load();
            if (state == null) {
                response.put("phase", "PREPARE");
            } else {
                response.put("phase", state.phase().name()).put("step", state.step()).put("round", state.round());
            }
        }
        output.writeBytes(mapper.writeValueAsBytes(response));
        output.flush();
        return exitCode;
    }

    /** 返回这次任务最近的现场。 */
    @Override
    public RunState Load() {
        return latest;
    }

    /** 每次外部操作前后用 state 更新内存现场。 */
    @Override
    public void Save(RunState state) {
        latest = state;
    }
}
