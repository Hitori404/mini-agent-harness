package com.xq.miniagent;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 用独立 JVM 和本机脚本模型验证执行器的单任务标准输入输出协议。 */
class ExecutorTest implements HttpHandler {
    private static final String input = """
            {"taskId":"task-1","traceId":"trace-1","request":{"sessionId":"study","message":"记住：新笔记","skill":"note"},
             "skillText":"按时间排序","tools":["current_time"],
             "memory":{"summary":"","longMemory":"旧笔记","compressedThrough":0},
             "recent":[{"turnId":1,"question":"前一问","answer":"前一答"}]}
            """;
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private volatile int released;
    private volatile boolean failModel;
    private volatile boolean sentAuthorization;
    private volatile boolean useRemote;
    private volatile String remoteName;
    private volatile int discoveries;
    @TempDir
    Path directory;

    /** 在回环地址上启动脚本服务。 */
    @BeforeEach
    void Start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this);
        server.start();
    }

    /** 关闭脚本服务。 */
    @AfterEach
    void Stop() {
        server.stop(0);
    }

    /** 将任务正文 body 交给子进程，核对退出码 exitCode 并读取唯一的输出对象。 */
    private JsonNode Execute(String body, int exitCode) throws Exception {
        String javaCommand = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(javaCommand, "-cp", classPath,
                MiniAgentHarnessApplication.class.getName(), "--executor");
        builder.directory(directory.toFile());
        builder.redirectError(directory.resolve("stderr.txt").toFile());
        builder.redirectOutput(directory.resolve("stdout.json").toFile());
        builder.environment().clear();
        builder.environment().put("EXECUTOR_MODEL_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/chat");
        builder.environment().put("EXECUTOR_MODEL_NAME", "script");
        builder.environment().put("EXECUTOR_MCP_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
        builder.environment().put("AGENT_MODEL_API_KEY", "not-for-executor");
        Process process = builder.start();
        try {
            try (var stream = process.getOutputStream()) {
                stream.write(body.getBytes(StandardCharsets.UTF_8));
            }
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "执行器应在一项任务结束后退出");
            String output = java.nio.file.Files.readString(directory.resolve("stdout.json"));
            assertEquals(exitCode, process.exitValue(), output + new String(
                    java.nio.file.Files.readAllBytes(directory.resolve("stderr.txt")), StandardCharsets.UTF_8));
            return mapper.reader(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(output);
        } finally {
            process.destroyForcibly();
        }
    }

    /** 脚本先请求工具，再给出最终答复，保留本次 exchange 收到的完整请求。 */
    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (exchange.getRequestHeaders().containsKey("Authorization")) {
                sentAuthorization = true;
            }
            if ("/mcp".equals(exchange.getRequestURI().getPath())) {
                HandleMcp(exchange);
                return;
            }
            requests.add(mapper.readTree(exchange.getRequestBody()));
            if (failModel && requests.size() == 2) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            String response = requests.size() == 1 ? """
                    {"choices":[{"message":{"role":"assistant","tool_calls":[
                    {"id":"time","type":"function","function":{"name":"current_time","arguments":"{}"}}]}}],
                    "usage":{"prompt_tokens":12,"completion_tokens":3}}
                    """ : """
                    {"choices":[{"message":{"role":"assistant","content":"完成"}}],
                    "usage":{"prompt_tokens":25,"completion_tokens":4}}
                    """;
            if (useRemote && requests.size() == 1) {
                response = """
                        {"choices":[{"message":{"role":"assistant","tool_calls":[
                        {"id":"time","type":"function","function":{"name":"current_time","arguments":"{}"}},
                        {"id":"read","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}]}}]}
                        """;
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    /** 在 exchange 上仅提供调用服务，记录实际访问的工具原名及全量目录请求。 */
    private void HandleMcp(HttpExchange exchange) throws IOException {
        if ("DELETE".equals(exchange.getRequestMethod())) {
            released++;
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        JsonNode request = mapper.readTree(exchange.getRequestBody());
        var response = mapper.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", request.path("id"));
        var result = response.putObject("result");
        switch (request.path("method").stringValue()) {
            case "initialize":
                exchange.getResponseHeaders().set("Mcp-Session-Id", "test-only");
                result.put("protocolVersion", "2025-06-18").putObject("capabilities").putObject("tools");
                break;
            case "notifications/initialized":
                exchange.sendResponseHeaders(202, -1);
                return;
            case "tools/list":
                discoveries++;
                exchange.sendResponseHeaders(403, -1);
                return;
            case "tools/call":
                remoteName = request.path("params").path("name").stringValue();
                result.putArray("content").addObject().put("type", "text").put("text", "本次笔记");
                break;
            default:
                exchange.sendResponseHeaders(400, -1);
                return;
        }
        byte[] bytes = mapper.writeValueAsBytes(response);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** 未授权工具按编号返回失败，模型中断时退出并给出所在步骤，两条路径都关闭远端会话。 */
    @Test
    void ReleasesResourcesOnToolFailureAndModelInterruption() throws Exception {
        useRemote = true;
        var task = (tools.jackson.databind.node.ObjectNode) mapper.readTree(input);
        task.remove("tools");
        task.putArray("mcpTools").addObject().put("name", "note.read").put("description", "本次读取")
                .put("parametersJson", "{\"type\":\"object\"}");
        String body = task.toString();
        JsonNode completed = Execute(body, 0);
        assertEquals(1, released);
        assertEquals(1, requests.getFirst().path("tools").size());
        assertEquals("本次读取", requests.getFirst().path("tools").path(0).path("function").path("description").stringValue());
        assertEquals("note.read", remoteName);
        assertTrue(completed.path("result").path("steps").path(1).stringValue().contains("失败"));
        JsonNode messages = requests.getLast().path("messages");
        assertEquals("time", messages.path(messages.size() - 2).path("tool_call_id").stringValue());
        assertEquals("read", messages.path(messages.size() - 1).path("tool_call_id").stringValue());
        assertEquals("本次笔记", messages.path(messages.size() - 1).path("content").stringValue());
        requests.clear();
        failModel = true;
        JsonNode failed = Execute(body, 1);
        assertEquals(2, released);
        assertEquals("CALL_MODEL", failed.path("phase").stringValue());
        assertEquals("TemporaryModelFailure", failed.path("error").stringValue());
        assertEquals(4, failed.path("step").intValue());
        assertEquals(0, discoveries);
        assertFalse(failed.has("memory"));
        assertFalse(failed.has("result"));
        assertFalse(sentAuthorization);
    }

    /** 即使参数定义不同，执行器也必须在请求模型或发现工具前拒绝重复的 MCP 原名。 */
    @Test
    void RejectsDuplicateRemoteNameInSuppliedTools() throws Exception {
        var task = (tools.jackson.databind.node.ObjectNode) mapper.readTree(input);
        var definitions = task.putArray("mcpTools");
        definitions.addObject().put("name", "note.read").put("parametersJson", "{\"type\":\"object\"}");
        definitions.addObject().put("name", "note.read").put("parametersJson", "{\"type\":\"object\",\"properties\":{}}");
        JsonNode failed = Execute(task.toString(), 1);
        assertEquals("PREPARE", failed.path("phase").stringValue());
        assertEquals("IllegalArgumentException", failed.path("error").stringValue());
        assertTrue(requests.isEmpty());
        assertEquals(0, discoveries);
        assertNull(remoteName);
    }

    /** 多项任务或未实现的文件权限均在请求模型前拒绝。 */
    @Test
    void RejectsExtraTasksAndHostFileAccess() throws Exception {
        assertEquals("PREPARE", Execute(input + input, 1).path("phase").stringValue());
        assertEquals("PREPARE", Execute(input.replace("current_time", "read_file"), 1).path("phase").stringValue());
        assertTrue(requests.isEmpty());
    }

    /** 单次执行只使用指定的技能、历史和工具，返回调用方待提交的记忆与用量。 */
    @Test
    void RunsOneTaskWithoutSpringOrDatabase() throws Exception {
        JsonNode output = Execute(input, 0);
        assertEquals("FINISH", output.path("phase").stringValue());
        assertEquals("task-1", output.path("taskId").stringValue());
        JsonNode result = output.path("result");
        assertEquals("trace-1", result.path("traceId").stringValue());
        assertEquals("完成", result.path("reply").stringValue());
        assertEquals(3, result.path("steps").size());
        assertEquals(37, result.path("inputTokens").intValue());
        assertEquals(7, result.path("outputTokens").intValue());
        assertEquals("旧笔记\n新笔记", output.path("memory").path("longMemory").stringValue());
        assertEquals(2, requests.size());
        assertEquals(1, requests.getFirst().path("tools").size());
        assertTrue(requests.getFirst().toString().contains("按时间排序"));
        assertTrue(requests.getFirst().toString().contains("前一答"));
        JsonNode messages = requests.getLast().path("messages");
        JsonNode tool = messages.path(messages.size() - 1);
        assertEquals("time", tool.path("tool_call_id").stringValue());
        java.time.OffsetDateTime.parse(tool.path("content").stringValue());
    }
}
