package com.xq.miniagent;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 通过真实 HTTP 入口测试应用，模型和 MCP 仅访问本机，MySQL 使用显式指定的测试库。 */
@EnabledIfEnvironmentVariable(named = "AGENT_TEST_DB_URL",
        matches = "jdbc:mysql://[a-zA-Z0-9.-]+(?::[0-9]+)?/mini_agent_harness_test\\w*")
class AgentHttpTest implements HttpHandler {

    @TempDir
    Path workspace;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newHttpClient();
    private final String sessionId = "Study-" + UUID.randomUUID();
    private HttpServer upstream;
    private ConfigurableApplicationContext application;
    private URI endpoint;
    private volatile JsonNode lastInput;
    private volatile String pendingCalls;
    private volatile String remoteName;
    private volatile int released;
    private volatile boolean failDiscovery;
    private volatile boolean invalidCursor;

    /** 在本机随机端口提供模型服务并启动示例。 */
    @BeforeEach
    void Start() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", this);
        upstream.start();
        StartApplication();
    }

    /** 启动新实例，沿用本次测试的专用数据库和工作区。 */
    private void StartApplication() {
        String base = "http://127.0.0.1:" + upstream.getAddress().getPort();
        application = SpringApplication.run(MiniAgentHarnessApplication.class,
                "--server.port=0", "--agent.api-key=caller", "--agent.admin-key=manager", "--spring.datasource.url=" + System.getenv("AGENT_TEST_DB_URL"),
                "--agent.workspace=" + workspace, "--agent.model.url=" + base + "/chat",
                "--agent.model.name=local", "--agent.model.api-key=local", "--agent.mcp-url=" + base + "/mcp");
        int port = ((WebServerApplicationContext) application).getWebServer().getPort();
        endpoint = URI.create("http://127.0.0.1:" + port + "/agent/run");
    }

    /** 每个用例结束后释放 HTTP 服务和数据库连接池。 */
    @AfterEach
    void Stop() {
        if (application != null) {
            application.close();
        }
        upstream.stop(0);
    }

    /** 用 id、message 和可选 skill 调用公开入口，核对 status 后返回 JSON。 */
    private JsonNode Run(String id, String message, String skill, int status) throws Exception {
        ObjectNode body = mapper.createObjectNode().put("sessionId", id).put("message", message);
        if (skill != null) {
            body.put("skill", skill);
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        JsonNode result = mapper.readTree(response.body());
        assertFalse(result.path("traceId").stringValue("").isBlank());
        return result;
    }

    /** 切换会话和重启后，只有大小写完全相同的会话能恢复之前的记忆。 */
    @Test
    void RestoresOnlyTheMatchingSessionAfterRestart() throws Exception {
        JsonNode first = Run(sessionId, "记住：面试记录🌱", null, 200);
        assertEquals("收到", first.path("reply").stringValue());
        assertTrue(first.path("estimated").booleanValue());
        application.close();
        StartApplication();
        Run(sessionId.toLowerCase(), "继续", null, 200);
        assertFalse(lastInput.toString().contains("面试记录"));
        Run(sessionId, "继续", null, 200);
        assertTrue(lastInput.toString().contains("本会话的长期记忆"));
        assertTrue(lastInput.toString().contains("面试记录🌱"));
        assertTrue(lastInput.toString().contains("收到"));
    }

    /** 本地写入后读取同一文件，再调用远端工具。响应里的每份结果都应保留自己的编号。 */
    @Test
    void CombinesLocalAndRemoteTools() throws Exception {
        Path skill = Files.createDirectories(workspace.resolve("skills/review"));
        Files.writeString(skill.resolve("SKILL.md"), "先给结论");
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
                {"id":"a","type":"function","function":{"name":"write_file","arguments":"{\\"path\\":\\"a.txt\\",\\"content\\":\\"笔记\\"}"}},
                {"id":"b","type":"function","function":{"name":"read_file","arguments":"{\\"path\\":\\"a.txt\\"}"}},
                {"id":"c","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}
                ]}}]}
                """;
        JsonNode result = Run(sessionId, "写入笔记并查询", "review", 200);
        assertEquals(5, result.path("steps").size());
        JsonNode messages = lastInput.path("messages");
        assertTrue(messages.path(0).path("content").stringValue().contains("先给结论"));
        assertEquals(3, messages.path(2).path("tool_calls").size());
        assertEquals("a", messages.path(3).path("tool_call_id").stringValue());
        assertEquals("b", messages.path(4).path("tool_call_id").stringValue());
        assertEquals("笔记", messages.path(4).path("content").stringValue());
        assertEquals("c", messages.path(5).path("tool_call_id").stringValue());
        assertEquals("远程笔记", messages.path(5).path("content").stringValue());
        assertEquals("note.read", remoteName);
        assertEquals(1, released);
    }

    /** 工具发现失败时尚未调用模型，也要释放已经建立的 MCP 会话。 */
    @Test
    void ClosesRemoteSessionWhenDiscoveryFails() throws Exception {
        failDiscovery = true;
        Run(sessionId, "查询", null, 502);
        assertNull(lastInput);
        assertEquals(1, released);
        failDiscovery = false;
        Run(sessionId, "查询", "missing", 400);
        assertNull(lastInput);
        assertEquals(2, released);
    }

    /** 分页游标类型错误时拒绝不完整的工具列表，关闭远端会话。 */
    @Test
    void RejectsMalformedDiscoveryCursor() throws Exception {
        invalidCursor = true;
        Run(sessionId, "查询工具", null, 502);
        assertNull(lastInput);
        assertEquals(1, released);
    }

    /** 返回重复调用编号时拒绝整组操作，不产生远程调用和持久化记忆。 */
    @Test
    void RejectsDuplicateToolCallsBeforeExecution() throws Exception {
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}},
                {"id":"a","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}
                ]}}]}
                """;
        Run(sessionId, "记住：不应写入", null, 502);
        assertNull(remoteName);
        assertEquals(1, released);
        Run(sessionId, "继续", null, 200);
        assertFalse(lastInput.toString().contains("不应写入"));
    }

    /** 调用 path，按需提供凭据 key、幂等键 token 和 JSON body，确认 expected 并返回响应。 */
    private JsonNode Api(String path, String key, String token, String body, int expected) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint.resolve("/agent/" + path));
        if (key != null) {
            request.header("X-API-Key", key);
        }
        if (token != null) {
            request.header("Idempotency-Key", token);
        }
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    /** 创建指定会话 id 和消息 message 的请求体。 */
    private String Body(String id, String message) {
        return mapper.createObjectNode().put("sessionId", id).put("message", message).toString();
    }

    /** 只有授权的新请求占用序号。重复请求沿用任务编号，冲突和无凭据请求均不改变队列。 */
    @Test
    void AcceptsOncePerSessionAndKey() throws Exception {
        String body = Body(sessionId, "学习");
        Api("tasks", null, "key", body, 401);
        Api("tasks", "bad", "key", body, 401);
        Api("tasks", "caller", null, body, 400);
        JsonNode first = Api("tasks", "caller", "key", body, 202);
        assertEquals(1, first.path("sequenceNo").longValue());
        assertEquals("PENDING", first.path("status").stringValue());
        assertEquals(sessionId, first.path("sessionId").stringValue());
        String path = "tasks/" + first.get("taskId").stringValue();
        Api(path, "bad", null, null, 401);
        Api("tasks/absent", "caller", null, null, 404);
        JsonNode duplicate = Api("tasks", "caller", "key", body, 202);
        assertNotEquals(first.get("traceId"), duplicate.get("traceId"));
        assertEquals(first.get("taskId"), duplicate.get("taskId"));
        Api("tasks", "caller", "key", Body(sessionId, "其他"), 409);
        Api("tasks", "caller", "key", body.replace("}", ",\"skill\":\"review\"}"), 409);
        assertEquals(first.get("taskId"), Api(path, "caller", null, null, 200).get("taskId"));
        assertEquals(2, Api("tasks", "caller", "new", body, 202).path("sequenceNo").longValue());
        assertEquals(1, Api("tasks", "caller", "key", Body(sessionId.toLowerCase(), "学习"), 202)
                .path("sequenceNo").longValue());
    }

    /** 在后台提交携带同一 token 的请求 body，返回待检查的 HTTP 响应。 */
    private java.util.concurrent.CompletableFuture<HttpResponse<String>> StartRequest(
            String path, String token, String body) {
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/agent/" + path))
                .header("Content-Type", "application/json").header("X-API-Key", "caller")
                .header("Idempotency-Key", token).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    /** 并发首次受理时只能创建一个任务，每个 HTTP 请求仍有独立编号。 */
    @Test
    void DeduplicatesConcurrentRequests() throws Exception {
        String body = Body(sessionId, "一次");
        var left = StartRequest("tasks", "one", body);
        var right = StartRequest("tasks", "one", body);
        assertEquals(202, left.get().statusCode());
        assertEquals(202, right.get().statusCode());
        JsonNode first = mapper.readTree(left.get().body());
        JsonNode second = mapper.readTree(right.get().body());
        assertEquals(first.get("taskId"), second.get("taskId"));
        assertEquals(first.get("sequenceNo"), second.get("sequenceNo"));
        assertNotEquals(first.get("traceId"), second.get("traceId"));
    }

    /** 只在显式授权的测试库中注入事务故障，触发器限定本次随机会话。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void RollsBackSubmissionIfHeadCannotBeUpdated() throws Exception {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        String trigger = "queue_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_queue FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND NEW.head_task_id IS NOT NULL "
                + "THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        try {
            Api("tasks", "caller", "old", Body(sessionId, "不应受理"), 500);
        } finally {
            jdbc.execute("DROP TRIGGER " + trigger);
        }
        JsonNode first = Api("tasks", "caller", "old", Body(sessionId, "重新受理"), 202);
        assertEquals(1, first.path("sequenceNo").longValue());
    }

    /** 按 exchange 的路径模拟模型或 MCP，整个测试不使用远程连接。 */
    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if ("DELETE".equals(exchange.getRequestMethod())) {
                released++;
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            if ("/mcp".equals(exchange.getRequestURI().getPath())) {
                HandleMcp(exchange, request);
                return;
            }
            lastInput = request;
            String reply = pendingCalls;
            pendingCalls = null;
            if (reply == null) {
                reply = """
                        {"choices":[{"message":{"role":"assistant","content":"收到"}}]}
                        """;
            }
            Send(exchange, reply);
        }
    }

    /** 将 request 转换为协议响应，使用 exchange 返回会话编号和调用结果。 */
    private void HandleMcp(HttpExchange exchange, JsonNode request) throws IOException {
        ObjectNode response = mapper.createObjectNode().put("jsonrpc", "2.0");
        response.set("id", request.path("id"));
        ObjectNode result = response.putObject("result");
        switch (request.path("method").stringValue()) {
            case "initialize":
                exchange.getResponseHeaders().set("Mcp-Session-Id", "local-session");
                result.put("protocolVersion", "2025-06-18").putObject("capabilities").putObject("tools");
                break;
            case "notifications/initialized":
                exchange.sendResponseHeaders(202, -1);
                return;
            case "tools/list":
                if (failDiscovery) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                result.putArray("tools").addObject().put("name", "note.read")
                        .putObject("inputSchema").put("type", "object");
                if (invalidCursor) {
                    result.put("nextCursor", 2);
                }
                break;
            case "tools/call":
                remoteName = request.path("params").path("name").stringValue();
                result.putArray("content").addObject().put("type", "text").put("text", "远程笔记");
                break;
            default:
                exchange.sendResponseHeaders(400, -1);
                return;
        }
        Send(exchange, response.toString());
    }

    /** 把 reply 作为 JSON 发送给 exchange 对应的本机客户端。 */
    private void Send(HttpExchange exchange, String reply) throws IOException {
        byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
