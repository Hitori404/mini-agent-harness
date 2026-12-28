package com.xq.miniagent;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用独立 JVM 和本机脚本模型验证执行器的单任务标准输入输出协议。 */
@DisplayName("单任务执行器的子进程协议")
class ExecutorTest implements HttpHandler {
    private static final String INPUT = """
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
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this);
        server.start();
    }

    /** 关闭脚本服务。 */
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** 将任务正文 body 交给子进程，核对退出码 exitCode 并读取唯一的输出对象。 */
    private JsonNode execute(String body, int exitCode) throws Exception {
        String javaCommand = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(javaCommand, "-Dstderr.encoding=UTF-8", "-cp", classPath,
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
            try (OutputStream stream = process.getOutputStream()) {
                stream.write(body.getBytes(StandardCharsets.UTF_8));
            }
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "执行器应在一项任务结束后退出");
            String output = Files.readString(directory.resolve("stdout.json"));
            String diagnostics = Files.readString(directory.resolve("stderr.txt"));
            assertEquals(exitCode, process.exitValue(), output + diagnostics);
            assertFalse(diagnostics.contains("not-for-executor"));
            assertFalse(diagnostics.contains("新笔记"));
            return mapper.reader(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(output);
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
                handleMcp(exchange);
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
    private void handleMcp(HttpExchange exchange) throws IOException {
        if ("DELETE".equals(exchange.getRequestMethod())) {
            released++;
            exchange.sendResponseHeaders(204, -1);
            return;
        }
        JsonNode request = mapper.readTree(exchange.getRequestBody());
        ObjectNode response = mapper.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", request.path("id"));
        ObjectNode result = response.putObject("result");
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

    @Test
    @DisplayName("未授权工具返回配对失败，模型中断报告步骤，两条路径都释放远端会话")
    void releasesResourcesOnToolFailureAndModelInterruption() throws Exception {
        useRemote = true;
        ObjectNode task = (ObjectNode) mapper.readTree(INPUT);
        task.remove("tools");
        task.putArray("mcpTools").addObject().put("name", "note.read").put("description", "本次读取")
                .put("parametersJson", "{\"type\":\"object\"}");
        String body = task.toString();
        JsonNode completed = execute(body, 0);
        assertEquals(1, released);
        assertEquals(1, requests.getFirst().path("tools").size());
        JsonNode remoteTool = requests.getFirst().path("tools").path(0).path("function");
        assertEquals("本次读取", remoteTool.path("description").stringValue());
        assertEquals("note.read", remoteName);
        assertTrue(completed.path("result").path("steps").path(1).stringValue().contains("失败"));
        JsonNode messages = requests.getLast().path("messages");
        assertEquals("time", messages.path(messages.size() - 2).path("tool_call_id").stringValue());
        assertEquals("read", messages.path(messages.size() - 1).path("tool_call_id").stringValue());
        assertEquals("本次笔记", messages.path(messages.size() - 1).path("content").stringValue());
        requests.clear();
        failModel = true;
        JsonNode failed = execute(body, 1);
        assertEquals(2, released);
        assertEquals(Set.of("taskId", "phase", "error", "step", "round"), Set.copyOf(failed.propertyNames()));
        assertEquals("task-1", failed.path("taskId").stringValue());
        assertEquals("CALL_MODEL", failed.path("phase").stringValue());
        assertEquals("TemporaryModelFailure", failed.path("error").stringValue());
        assertEquals(4, failed.path("step").intValue());
        assertEquals(2, failed.path("round").intValue());
        assertEquals(0, discoveries);
        assertFalse(failed.has("memory"));
        assertFalse(failed.has("result"));
        assertFalse(sentAuthorization);
    }

    @Test
    @DisplayName("相同 MCP 原名即使参数不同也在发现工具和请求模型前拒绝")
    void rejectsDuplicateRemoteNameInSuppliedTools() throws Exception {
        ObjectNode task = (ObjectNode) mapper.readTree(INPUT);
        ArrayNode definitions = task.putArray("mcpTools");
        definitions.addObject().put("name", "note.read").put("parametersJson", "{\"type\":\"object\"}");
        definitions.addObject().put("name", "note.read")
                .put("parametersJson", "{\"type\":\"object\",\"properties\":{}}");
        JsonNode failed = execute(task.toString(), 1);
        assertEquals(Set.of("taskId", "phase", "error"), Set.copyOf(failed.propertyNames()));
        assertEquals("PREPARE", failed.path("phase").stringValue());
        assertEquals("IllegalArgumentException", failed.path("error").stringValue());
        assertTrue(requests.isEmpty());
        assertEquals(0, discoveries);
        assertNull(remoteName);
    }

    @Test
    @DisplayName("多项任务、额外配置或未授权的主机文件访问均在请求模型前拒绝")
    void rejectsExtraTasksAndHostFileAccess() throws Exception {
        JsonNode extra = execute(INPUT + INPUT, 1);
        assertEquals("PREPARE", extra.path("phase").stringValue());
        assertEquals(Set.of("phase", "error"), Set.copyOf(extra.propertyNames()));
        ObjectNode task = (ObjectNode) mapper.readTree(INPUT);
        task.put("modelUrl", "untrusted");
        JsonNode unknown = execute(task.toString(), 1);
        assertEquals("PREPARE", unknown.path("phase").stringValue());
        assertEquals(Set.of("phase", "error"), Set.copyOf(unknown.propertyNames()));
        assertEquals("PREPARE", execute(INPUT.replace("current_time", "read_file"), 1).path("phase").stringValue());
        assertTrue(requests.isEmpty());
    }

    @Test
    @DisplayName("仅使用指定技能、历史和工具，成功后交回待提交的记忆与用量")
    void runsOneTaskWithoutSpringOrDatabase() throws Exception {
        JsonNode output = execute(INPUT, 0);
        assertEquals(Set.of("taskId", "phase", "unconfirmedCost", "result", "memory"),
                Set.copyOf(output.propertyNames()));
        assertFalse(output.path("unconfirmedCost").booleanValue());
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
        OffsetDateTime.parse(tool.path("content").stringValue());
    }
}
