package com.xq.miniagent;

import com.alibaba.opensandbox.sandbox.SandboxManager;
import com.alibaba.opensandbox.sandbox.config.ConnectionConfig;
import com.alibaba.opensandbox.sandbox.domain.exceptions.SandboxNotFoundException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.xq.miniagent.sandbox.OpenSandboxGateway;
import com.xq.miniagent.sandbox.SandboxGateway;
import com.xq.miniagent.sandbox.TestSandboxGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通过真实 HTTP 入口测试应用，模型和 MCP 仅访问本机，MySQL 使用显式指定的测试库。 */
@EnabledIfEnvironmentVariable(named = "AGENT_TEST_DB_URL",
        matches = "jdbc:mysql://[a-zA-Z0-9.-]+(?::[0-9]+)?/mini_agent_harness_test\\w*")
class AgentHttpIT implements HttpHandler {

    @TempDir
    Path workspace;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient client = HttpClient.newHttpClient();
    private final List<InputStream> streams = new CopyOnWriteArrayList<>();
    private final ExecutorService upstreamWorkers = Executors.newVirtualThreadPerTaskExecutor();
    private final String sessionId = "Study-" + UUID.randomUUID();
    private HttpServer upstream;
    private ConfigurableApplicationContext application;
    private URI endpoint;
    private volatile JsonNode lastInput;
    private final CountDownLatch paused = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger requests = new AtomicInteger();
    private volatile String pauseMessage;
    private boolean scheduling = true;
    private String mcpPath = "/mcp";
    private int checkpointBytes = 4194304;
    private volatile String pendingCalls;
    private final List<JsonNode> inputs = new CopyOnWriteArrayList<>();
    private final Queue<Integer> failures = new ConcurrentLinkedQueue<>();
    private volatile int toolRounds;
    private volatile String followingReply;
    private volatile String remoteName;
    private volatile boolean collidingNames;
    private volatile boolean removeOriginal;
    private volatile boolean changeSchema;
    private volatile String remoteArguments;
    private volatile boolean loseRemoteReply;
    private volatile boolean dropBeforeWrite;
    private final AtomicInteger writes = new AtomicInteger();
    private volatile int released;
    private volatile boolean failDiscovery;
    private volatile int remoteFailure;
    private volatile boolean invalidCursor;
    private volatile boolean duplicateRemotePage;
    private final TestSandboxGateway sandbox = new TestSandboxGateway();
    private boolean realSandbox;
    private String idle = "30m";
    private String interval = "5m";
    private String ttl = "60m";
    private int waitMillis;
    private int retryMillis = 200;
    private int contextTokens = 8192;
    private boolean approvals;
    private String approvalTimeout = "30m";
    private String heartbeat;
    private String adminKey = "manager";

    /** 在本机随机端口提供模型服务并启动示例。 */
    @BeforeEach
    void startServers(TestInfo test) throws IOException {
        realSandbox = test.getTags().contains("sandbox") && "true".equals(System.getenv("AGENT_TEST_SANDBOX"));
        waitMillis = realSandbox ? 30000 : 900;
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", this);
        upstream.setExecutor(upstreamWorkers);
        upstream.start();
        startApplication();
    }

    /** 启动新实例，沿用本次测试的专用数据库和工作区。 */
    private void startApplication() {
        String base = "http://127.0.0.1:" + upstream.getAddress().getPort();
        SpringApplication app = new SpringApplication(MiniAgentHarnessApplication.class);
        app.addInitializers(context -> ((GenericApplicationContext) context).registerBean(
                "sandboxDouble", SandboxGateway.class, () -> {
                    if (realSandbox) {
                        sandbox.use(context.getBean(OpenSandboxGateway.class));
                    }
                    return sandbox;
                }, bean -> bean.setPrimary(true)));
        List<String> options = new ArrayList<>(List.of(
                "--agent.approval.enabled=" + approvals, "--agent.approval.timeout=" + approvalTimeout,
                "--agent.retry-delay-ms=" + retryMillis, "--agent.wait-ms=" + waitMillis,
                "--agent.sandbox.delay=50ms", "--agent.sandbox.idle=" + idle,
                "--agent.sandbox.interval=" + interval, "--agent.sandbox.ttl=" + ttl,
                "--agent.scheduling=" + scheduling, "--agent.scan-ms=50",
                "--server.port=0", "--agent.api-key=old-shared", "--agent.admin-key=" + adminKey,
                "--agent.callers=alice=caller,bob=visitor,third=third\"secret",
                "--agent.workbench.owner=alice",
                "--agent.workbench.key=" + java.util.Base64.getEncoder().encodeToString(new byte[32]),
                "--spring.datasource.url=" + System.getenv("AGENT_TEST_DB_URL"),
                "--agent.checkpoint-bytes=" + checkpointBytes, "--agent.context-tokens=" + contextTokens,
                "--agent.workspace=" + workspace, "--agent.model.url=" + base + "/chat",
                "--agent.model.name=local", "--agent.model.api-key=local", "--agent.mcp-url=" + base + mcpPath));
        if (heartbeat != null) {
            options.add("--agent.events.heartbeat=" + heartbeat);
        }
        application = app.run(options.toArray(String[]::new));
        int port = ((WebServerApplicationContext) application).getWebServer().getPort();
        endpoint = URI.create("http://127.0.0.1:" + port + "/agent/run");
    }

    /** 先唤醒被测试暂停的调用，再关闭应用和本机服务。初始化或断言失败时也释放客户端与线程。 */
    @AfterEach
    void stopServers() throws IOException {
        release.countDown();
        for (InputStream stream : streams) {
            stream.close();
        }
        try (upstreamWorkers; client) {
            try {
                if (application != null) {
                    application.close();
                    sandbox.cleanup();
                }
            } finally {
                if (upstream != null) {
                    upstream.stop(0);
                }
            }
        }
    }

    /** 重启后从新应用取得连接池，避免沿用已关闭的数据库连接。 */
    private JdbcTemplate currentJdbc() {
        return application.getBean(JdbcTemplate.class);
    }

    private int countTurns(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM agent_turn WHERE session_id=?", Integer.class, sessionId);
    }

    /** 用 id、message 和可选 skill 调用公开入口，核对 status 后返回 JSON。 */
    private JsonNode run(String id, String message, String skill, int status) throws Exception {
        ObjectNode body = mapper.createObjectNode().put("sessionId", id).put("message", message);
        if (skill != null) {
            body.put("skill", skill);
        }
        HttpRequest request = buildRequest("run", "caller", null, body.toString());
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        JsonNode result = mapper.readTree(response.body());
        assertFalse(result.path("traceId").stringValue("").isBlank());
        return result;
    }

    @Test
    @DisplayName("工具参数回显转义凭据时拒绝保存并停止调用")
    void rejectsEscapedCredentialsInsideToolArguments() throws Exception {
        String arguments = mapper.createObjectNode().put("path", "third\"secret").toString();
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"read_file","arguments":%s}}
                ]}}]}
                """.formatted(mapper.writeValueAsString(arguments));
        JsonNode failed = run(sessionId, "检查回显", null, 400);
        assertEquals("FAILED", failed.path("status").stringValue());
        assertEquals(1, requests.get());
        assertEquals(1, listSteps(failed).size());
    }

    @Test
    @DisplayName("重启后仅恢复大小写完全匹配的会话记忆")
    void restoresOnlyTheMatchingSessionAfterRestart() throws Exception {
        JsonNode first = run(sessionId, "记住：面试记录🌱", null, 200);
        assertEquals("收到", first.path("reply").stringValue());
        assertTrue(first.path("estimated").booleanValue());
        application.close();
        startApplication();
        run(sessionId.toLowerCase(), "继续", null, 200);
        assertFalse(lastInput.toString().contains("面试记录"));
        run(sessionId, "继续", null, 200);
        assertTrue(lastInput.toString().contains("本会话的长期记忆"));
        assertTrue(lastInput.toString().contains("面试记录🌱"));
        assertTrue(lastInput.toString().contains("收到"));
    }

    @Test
    @Tag("sandbox")
    @DisplayName("沙箱读写和时间、宿主技能和远端调用按原调用编号配对")
    void combinesLocalAndRemoteTools() throws Exception {
        Path skill = Files.createDirectories(workspace.resolve("skills/review"));
        Files.writeString(skill.resolve("SKILL.md"), "先给结论");
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
                {"id":"a","type":"function","function":{"name":"write_file",\
                "arguments":"{\\"path\\":\\"a.txt\\",\\"content\\":\\"笔记\\"}"}},
                {"id":"b","type":"function","function":{"name":"read_file","arguments":"{\\"path\\":\\"a.txt\\"}"}},
                {"id":"c","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}},
                {"id":"d","type":"function","function":{"name":"current_time","arguments":"{}"}}
                ]}}]}
                """;
        JsonNode result = run(sessionId, "写入笔记并查询", "review", 200);
        assertEquals(6, result.path("steps").size());
        JsonNode messages = lastInput.path("messages");
        assertTrue(messages.path(0).path("content").stringValue().contains("先给结论"));
        assertEquals(4, messages.path(2).path("tool_calls").size());
        assertEquals("a", messages.path(3).path("tool_call_id").stringValue());
        assertEquals("b", messages.path(4).path("tool_call_id").stringValue());
        assertEquals("笔记", messages.path(4).path("content").stringValue());
        assertEquals("c", messages.path(5).path("tool_call_id").stringValue());
        assertEquals("远程笔记", messages.path(5).path("content").stringValue());
        assertEquals("d", messages.path(6).path("tool_call_id").stringValue());
        OffsetDateTime time = OffsetDateTime.parse(messages.path(6).path("content").stringValue());
        assertEquals(ZoneId.systemDefault().getRules().getOffset(time.toInstant()), time.getOffset());
        String id = instance(sessionId);
        assertEquals(List.of(id + "/WRITE", id + "/READ", id + "/CLOCK"), sandbox.calls);
        assertEquals("note.read", remoteName);
        assertEquals(1, released);
    }

    @Test
    @DisplayName("发现工具或加载技能失败时释放 MCP 会话")
    void closesRemoteSessionWhenDiscoveryFails() throws Exception {
        failDiscovery = true;
        run(sessionId, "查询", null, 502);
        assertNull(lastInput);
        assertEquals(1, released);
        failDiscovery = false;
        run(sessionId, "查询", "missing", 400);
        assertNull(lastInput);
        assertEquals(2, released);
    }

    @Test
    @DisplayName("分页游标类型错误时拒绝目录并释放会话")
    void rejectsMalformedDiscoveryCursor() throws Exception {
        invalidCursor = true;
        run(sessionId, "查询工具", null, 502);
        assertNull(lastInput);
        assertEquals(1, released);
    }

    @Test
    @DisplayName("跨页工具原名重复时在调用模型前拒绝目录")
    void rejectsDuplicateRemoteNameAcrossPages() throws Exception {
        duplicateRemotePage = true;
        JsonNode failed = run(sessionId, "查询工具", null, 502);
        assertEquals("FAILED", failed.path("status").stringValue());
        assertTrue(listSteps(failed).isEmpty());
        assertEquals(0, requests.get());
        assertNull(remoteName);
        assertEquals(1, released);
    }

    @Test
    @DisplayName("调用编号重复时整组拒绝，不执行工具或保存记忆")
    void rejectsDuplicateToolCallsBeforeExecution() throws Exception {
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}},
                {"id":"a","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}
                ]}}]}
                """;
        run(sessionId, "记住：不应写入", null, 502);
        assertNull(remoteName);
        assertEquals(1, released);
        run(sessionId, "继续", null, 200);
        assertFalse(lastInput.toString().contains("不应写入"));
    }

    /** 调用 path，按需提供凭据 key、幂等键 token 和 JSON body，确认 expected 并返回响应。 */
    private JsonNode api(String path, String key, String token, String body, int expected) throws Exception {
        HttpRequest request = buildRequest(path, key, token, body);
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    /** 创建指向 path 的请求，按需设置凭据 key、幂等键 token 和正文 body。 */
    private HttpRequest buildRequest(String path, String key, String token, String body) {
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
        return request.build();
    }

    /** 创建指定会话 id 和消息 message 的请求体。 */
    private String taskPath(JsonNode task) {
        return "tasks/" + task.get("taskId").stringValue();
    }

    private String requestBody(String id, String message) {
        return mapper.createObjectNode().put("sessionId", id).put("message", message).toString();
    }

    @Test
    @DisplayName("工作台只还原本人对话和已提交记忆，搜索命中原任务，归档保留幂等记录")
    void workbenchHistory() throws Exception {
        String root = "workbench/sessions";
        String path = root + "/" + sessionId;
        String question = "记住：周二复习" + sessionId;
        String body = requestBody(sessionId, question);
        JsonNode task = api("run", "caller", "initial", body, 200);
        api(root, "bad", null, null, 401);
        JsonNode sessions = api(root, "caller", null, null, 200).path("data");
        assertTrue(sessions.toString().contains("周二复习"));
        assertFalse(api(root, "visitor", null, null, 200).toString().contains(sessionId));
        api(path, "visitor", null, null, 404);
        api(path, "visitor", null, "{\"pinned\":true}", 404);
        String search = "workbench/search";
        String query = "{\"query\":\"" + sessionId + "\"}";
        assertFalse(api(search, "visitor", null, query, 200).toString().contains(sessionId));
        assertTrue(api(search, "caller", null, query, 200).toString().contains(task.get("taskId").stringValue()));
        JsonNode detail = api(path, "caller", null, null, 200).path("data");
        assertEquals(question, detail.at("/messages/0/message").stringValue());
        assertEquals("收到", detail.at("/messages/0/task/reply").stringValue());
        assertTrue(detail.path("longMemory").stringValue().contains("周二复习"));
        assertFalse(detail.toString().contains("checkpoint"));
        assertFalse(detail.toString().contains("idempotency"));
        api(path, "caller", null, "{\"title\":\"学习\",\"pinned\":true,\"archived\":true}", 200);
        api("tasks", "caller", "later", body, 409);
        assertEquals(task.get("taskId"), api("tasks", "caller", "initial", body, 200).get("taskId"));
        api(path, "caller", null, "{\"archived\":false}", 200);
        assertEquals(detail.get("messages").size(), api(path, "caller", null, null, 200).at("/data/messages").size());
        assertEquals(1, requests.get());
    }

    @Test
    @DisplayName("执行中拒绝归档及所有模型变更，普通身份无管理权限")
    void workbenchBusy() throws Exception {
        pauseMessage = "暂停检查";
        api("tasks", "caller", "pause", requestBody(sessionId, pauseMessage), 202);
        assertTrue(paused.await(10, TimeUnit.SECONDS));
        try {
            api("workbench/sessions/" + sessionId, "caller", null, "{\"archived\":true}", 409);
            String models = "workbench/models";
            String config = """
                    {"name":"备用","url":"https://example.org/chat","model":"chat",
                     "apiKey":"test-only-credential","contextTokens":4096}
                    """;
            api(models, "visitor", null, null, 403);
            api(models, "visitor", null, config, 403);
            assertTrue(api(models, "caller", null, null, 200).at("/data/busy").booleanValue());
            api(models, "caller", null, config, 409);
            api(models + "/startup", "caller", null, config, 409);
            api(models + "/startup/activate", "caller", null, "{}", 409);
        } finally {
            release.countDown();
        }
    }

    @Test
    @DisplayName("成功、拒收和幂等重查保留原有的响应字段、空值和状态码")
    void preservesPublicTaskFields() throws Exception {
        JsonNode success = run(sessionId, "正常回答", null, 200);
        assertEquals(Set.of("traceId", "taskId", "sessionId", "sequenceNo", "status", "phase",
                "retryCount", "unconfirmedCost", "reply", "steps", "inputTokens", "outputTokens",
                "estimated", "cost"), Set.copyOf(success.propertyNames()));
        assertTrue(success.get("cost").isNull());

        pendingCalls = "{";
        String body = requestBody(sessionId, "无法解析回复");
        JsonNode failure = api("run", "caller", "failed", body, 502);
        assertEquals(Set.of("traceId", "taskId", "sessionId", "sequenceNo", "status", "phase",
                "retryCount", "unconfirmedCost", "inputTokens", "outputTokens", "estimated", "error"),
                Set.copyOf(failure.propertyNames()));
        assertTrue(failure.get("inputTokens").isNull());
        assertTrue(failure.get("outputTokens").isNull());
        JsonNode repeated = api("run", "caller", "failed", body, 200);
        assertEquals(failure.get("taskId"), repeated.get("taskId"));
        assertNotEquals(failure.get("traceId"), repeated.get("traceId"));
        assertEquals(2, requests.get());
    }

    @Test
    @DisplayName("空消息先校验调用凭据，排队和错误响应只包含协议允许的字段")
    void preservesBindingAndAuthorizationOrder() throws Exception {
        stopScheduling();
        JsonNode denied = api("tasks", "invalid", "key", requestBody(sessionId, " "), 401);
        JsonNode badRequest = api("tasks", "caller", "key", requestBody(sessionId, " "), 400);
        assertEquals(Set.of("traceId", "error"), Set.copyOf(denied.propertyNames()));
        assertEquals(Set.of("traceId", "error"), Set.copyOf(badRequest.propertyNames()));
        assertNotEquals(denied.get("traceId"), badRequest.get("traceId"));
        JsonNode pending = api("tasks", "caller", "key", requestBody(sessionId, "排队"), 202);
        assertEquals(Set.of("traceId", "taskId", "sessionId", "sequenceNo", "status", "phase",
                "retryCount", "unconfirmedCost"), Set.copyOf(pending.propertyNames()));
        assertEquals(1, pending.get("sequenceNo").longValue());
        cancelPending(sessionId);
    }

    @Test
    @DisplayName("会话归属限制所有任务入口并优先于幂等判重")
    void enforcesOwnershipAcrossAllEndpoints() throws Exception {
        stopScheduling();
        String body = requestBody(sessionId, "仅本人可见");
        api("tasks", "old-shared", "same", body, 401);
        JsonNode first = api("tasks", "caller", "same", body, 202);
        String path = "tasks/" + first.path("taskId").stringValue();
        String history = "sessions/" + sessionId + "/tasks";
        api("tasks", "visitor", "same", body, 404);
        api("run", "visitor", "same", requestBody(sessionId, "其他内容"), 404);
        api("tasks", "visitor", "new", body.replace("}", ",\"ownerId\":\"alice\"}"), 404);
        api(path, "visitor", null, null, 404);
        api(path + "/steps", "visitor", null, null, 404);
        api(path + "/cancel", "visitor", null, "{}", 404);
        api(path + "/resolve", "caller", null, "{}", 401);
        api(path + "/resolve", "visitor", null, "{}", 401);
        api(path, "manager", null, null, 401);
        assertTrue(api(history, "visitor", null, null, 200).path("tasks").isEmpty());
        assertEquals(1, api(history, "caller", null, null, 200).path("tasks").size());
        assertEquals("PENDING", api(path, "caller", null, null, 200).path("status").stringValue());
        assertEquals(first.path("taskId"), api("tasks", "caller", "same", body, 202).path("taskId"));
        assertEquals(2, api("tasks", "caller", "new", body, 202).path("sequenceNo").longValue());
        cancelPending(sessionId);
        assertEquals(0, requests.get());
    }

    @Test
    @DisplayName("未分配归属的任务暂停到管理员确认后再执行")
    @Tag("sandbox")
    void pausesUnassignedSessionBeforeDispatch() throws Exception {
        stopScheduling();
        String body = requestBody(sessionId, "旧任务");
        JsonNode pending = api("tasks", "caller", "old", body, 202);
        JdbcTemplate jdbc = currentJdbc();
        jdbc.update("UPDATE agent_session_owner SET owner_id=NULL WHERE session_id=?", sessionId);
        String disabled = sessionId + "D";
        JsonNode disabledTask = api("tasks", "caller", "disabled", requestBody(disabled, "停用"), 202);
        jdbc.update("UPDATE agent_session_owner SET owner_id='disabled' WHERE session_id=?", disabled);
        restart();
        api("tasks", "visitor", "old", body, 404);
        api("tasks/" + pending.path("taskId").stringValue(), "caller", null, null, 404);
        run(sessionId.toLowerCase(), "可执行", null, 200);
        assertEquals(1, sandbox.creations.get());
        assertEquals("PENDING", currentJdbc().queryForObject("SELECT status FROM agent_task WHERE task_id=?",
                String.class, disabledTask.get("taskId").stringValue()));
        currentJdbc().update("UPDATE agent_session_owner SET owner_id='alice' WHERE session_id=?", disabled);
        awaitStatus(disabledTask, "SUCCEEDED");
        assertEquals(2, requests.get());
        assertEquals(2, released);
        currentJdbc().update(
                "UPDATE agent_session_owner SET owner_id='alice' WHERE session_id=?", sessionId);
        awaitStatus(pending, "SUCCEEDED");
        assertEquals(3, requests.get());
    }

    @Test
    @DisplayName("两人并发首次提交时仅一人取得会话归属")
    void assignsANewSessionToOnlyOneCaller() throws Exception {
        stopScheduling();
        String body = requestBody(sessionId, "同时受理");
        CompletableFuture<HttpResponse<String>> first = startRequest("tasks", "key", body);
        HttpRequest competing = buildRequest("tasks", "visitor", "key", body);
        CompletableFuture<HttpResponse<String>> second =
                client.sendAsync(competing, HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> left = first.get();
        HttpResponse<String> right = second.get();
        boolean aliceWon = left.statusCode() == 202;
        assertEquals(202, aliceWon ? left.statusCode() : right.statusCode());
        assertEquals(404, aliceWon ? right.statusCode() : left.statusCode());
        String owner = aliceWon ? "caller" : "visitor";
        String other = aliceWon ? "visitor" : "caller";
        JsonNode accepted = mapper.readTree(aliceWon ? left.body() : right.body());
        String path = "tasks/" + accepted.path("taskId").stringValue();
        assertEquals(1, accepted.path("sequenceNo").longValue());
        api(path, other, null, null, 404);
        api(path + "/cancel", other, null, "{}", 404);
        assertEquals("CANCELLED", api(path + "/cancel", owner, null, "{}", 200).path("status").stringValue());
        assertEquals(0, requests.get());
    }

    @Test
    @DisplayName("旧目录不能自动认领，不同会话隔离文件和记忆")
    void scopesFilesAndConversationBeforeRunningTools() throws Exception {
        Path root = workspace;
        workspace = workspace.resolve("missing").resolve("..");
        restart();
        String legacy = "Old-" + sessionId;
        String directory = HexFormat.of().formatHex(legacy.getBytes(StandardCharsets.UTF_8));
        Files.writeString(Files.createDirectories(root.resolve("sessions").resolve(directory)).resolve("a.txt"), "旧资料");
        api("run", "visitor", null, requestBody(legacy, "读取"), 404);
        assertEquals(0, requests.get());
        String write = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"w","type":"function","function":{"name":"write_file",\
                "arguments":"{\\"path\\":\\"a.txt\\",\\"content\\":\\"%s\\"}"}}
                ]}}]}
                """;
        String read = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"r","type":"function","function":{"name":"read_file","arguments":"{\\"path\\":\\"a.txt\\"}"}}
                ]}}]}
                """;
        pendingCalls = write.formatted("甲文件");
        String firstBody = requestBody(sessionId, "记住：甲记忆");
        JsonNode first = api("run", "caller", "same", firstBody, 200);
        api("run", "visitor", "same", firstBody, 404);
        api("tasks/" + first.path("taskId").stringValue(), "visitor", null, null, 404);
        assertEquals(2, requests.get());
        String other = sessionId.toLowerCase();
        pendingCalls = write.formatted("乙文件");
        api("run", "visitor", "same", requestBody(other, "记住：乙记忆"), 200);
        restart();
        pendingCalls = read;
        api("run", "visitor", null, requestBody(other, "读文件"), 200);
        assertTrue(lastInput.toString().contains("乙记忆"));
        assertFalse(lastInput.toString().contains("甲记忆"));
        assertTrue(lastInput.toString().contains("乙文件"));
        pendingCalls = read;
        run(sessionId, "读文件", null, 200);
        assertTrue(lastInput.toString().contains("甲记忆"));
        assertFalse(lastInput.toString().contains("乙记忆"));
        assertTrue(lastInput.toString().contains("甲文件"));
        assertEquals(8, requests.get());
    }

    @Test
    @DisplayName("同一会话的幂等键只受理一次，重复和冲突不占序号")
    @Tag("sandbox")
    void acceptsOncePerSessionAndKey() throws Exception {
        stopScheduling();
        String body = requestBody(sessionId, "学习");
        api("tasks", null, "key", body, 401);
        api("tasks", "bad", "key", body, 401);
        api("tasks", "caller", null, body, 400);
        JsonNode first = api("tasks", "caller", "key", body, 202);
        assertEquals(1, first.path("sequenceNo").longValue());
        assertEquals("PENDING", first.path("status").stringValue());
        assertEquals(sessionId, first.path("sessionId").stringValue());
        String path = taskPath(first);
        api(path, "bad", null, null, 401);
        api("tasks/absent", "caller", null, null, 404);
        JsonNode duplicate = api("tasks", "caller", "key", body, 202);
        assertNotEquals(first.get("traceId"), duplicate.get("traceId"));
        assertEquals(first.get("taskId"), duplicate.get("taskId"));
        api("tasks", "caller", "key", requestBody(sessionId, "其他"), 409);
        api("tasks", "caller", "key", body.replace("}", ",\"skill\":\"review\"}"), 409);
        assertEquals(first.get("taskId"), api(path, "caller", null, null, 200).get("taskId"));
        assertEquals(2, api("tasks", "caller", "new", body, 202).path("sequenceNo").longValue());
        assertEquals(1, api("tasks", "caller", "key", requestBody(sessionId.toLowerCase(), "学习"), 202)
                .path("sequenceNo").longValue());
        cancelPending(sessionId);
        cancelPending(sessionId.toLowerCase());
        assertEquals(0, sandbox.creations.get());
    }

    /** 在后台向 path 提交携带同一 token 的请求 body，返回待检查的 HTTP 响应。 */
    private CompletableFuture<HttpResponse<String>> startRequest(
            String path, String token, String body) {
        HttpRequest request = buildRequest(path, "caller", token, body);
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("并发重复请求共享任务并保留独立追踪编号")
    void deduplicatesConcurrentRequests() throws Exception {
        stopScheduling();
        String body = requestBody(sessionId, "一次");
        CompletableFuture<HttpResponse<String>> left = startRequest("tasks", "one", body);
        CompletableFuture<HttpResponse<String>> right = startRequest("tasks", "one", body);
        assertEquals(202, left.get().statusCode());
        assertEquals(202, right.get().statusCode());
        JsonNode first = mapper.readTree(left.get().body());
        JsonNode second = mapper.readTree(right.get().body());
        assertEquals(first.get("taskId"), second.get("taskId"));
        assertEquals(first.get("sequenceNo"), second.get("sequenceNo"));
        assertNotEquals(first.get("traceId"), second.get("traceId"));
        cancelPending(sessionId);
    }

    @Test
    @DisplayName("写入队首失败时回滚受理和序号分配")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void rollsBackSubmissionIfHeadCannotBeUpdated() throws Exception {
        stopScheduling();
        JdbcTemplate jdbc = currentJdbc();
        String trigger = "queue_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_queue FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND NEW.head_task_id IS NOT NULL "
                + "THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        try {
            JsonNode failure = api("tasks", "caller", "old", requestBody(sessionId, "不应受理"), 500);
            assertEquals(Set.of("timestamp", "status", "error", "path"), Set.copyOf(failure.propertyNames()));
            assertTrue(failure.get("timestamp").isString());
            assertEquals(500, failure.get("status").intValue());
            assertEquals("Internal Server Error", failure.get("error").stringValue());
            assertEquals("/agent/tasks", failure.get("path").stringValue());
        } finally {
            jdbc.execute("DROP TRIGGER " + trigger);
        }
        JsonNode first = api("tasks", "caller", "old", requestBody(sessionId, "重新受理"), 202);
        assertEquals(1, first.path("sequenceNo").longValue());
        cancelPending(sessionId);
    }

    /** 重启时暂不启用调度，便于观察受理状态。 */
    private void stopScheduling() {
        application.close();
        scheduling = false;
        startApplication();
    }

    /** 按任务 task 轮询直到出现 status，超时报告最后一次观察。 */
    private JsonNode awaitStatus(JsonNode task, String status) throws Exception {
        String path = taskPath(task);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(realSandbox ? 45 : 10);
        JsonNode current;
        // 通过公开状态观察调度，避免假设数据库或线程的执行速度。
        do {
            current = api(path, "caller", null, null, 200);
            if (status.equals(current.path("status").stringValue())) {
                return current;
            }
            TimeUnit.MILLISECONDS.sleep(30);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(current.toString());
    }

    @Test
    @DisplayName("同会话仅执行队首，其他会话可独立完成")
    void schedulesOnlySessionHeads() throws Exception {
        pauseMessage = "记住：first";
        String body = requestBody(sessionId, pauseMessage);
        JsonNode first = api("tasks", "caller", "one", body, 202);
        assertTrue(paused.await(5, TimeUnit.SECONDS));
        JsonNode second = api("tasks", "caller", "two", requestBody(sessionId, "second"), 202);
        JsonNode other = api("tasks", "caller", "one", requestBody(sessionId + "B", "independent"), 202);
        awaitStatus(other, "SUCCEEDED");
        awaitStatus(second, "PENDING");
        assertEquals(first.get("taskId"), api("tasks", "caller", "one", body, 202).get("taskId"));
        assertEquals(2, requests.get());
        release.countDown();
        awaitStatus(first, "SUCCEEDED");
        awaitStatus(second, "SUCCEEDED");
        assertTrue(lastInput.toString().contains("本会话的长期记忆"));
        assertTrue(lastInput.toString().contains("收到"));
        assertEquals("收到", api("tasks", "caller", "one", body, 200).path("reply").stringValue());
        assertEquals(3, requests.get());
    }

    @Test
    @DisplayName("最终交接失败时问答与记忆一起回滚，恢复后只提交一次")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void rollsBackFinalSubmission() throws Exception {
        JdbcTemplate jdbc = currentJdbc();
        String trigger = "finish_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_queue FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND NEW.head_task_id IS NULL "
                + "AND OLD.head_task_id IS NOT NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        JsonNode task;
        try {
            task = api("tasks", "caller", "final", requestBody(sessionId, "记住：rollback"), 202);
            awaitStatus(task, "RUNNING");
        } finally {
            stopScheduling();
            jdbc = currentJdbc();
            jdbc.execute("DROP TRIGGER " + trigger);
        }
        awaitStatus(task, "RUNNING");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM agent_task_event WHERE task_id=? AND event_type='TASK_SUCCEEDED'",
                Integer.class, task.get("taskId").asString()));
        List<JsonNode> before = readEvents(subscribe(task, "caller", null, 200), 4);
        assertEquals("MODEL_COMPLETED", before.getLast().get("eventType").asString());
        assertEquals(1, requests.get());
        assertEquals(0, countTurns(jdbc));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM agent_session WHERE session_id=?", Integer.class, sessionId));
        assertEquals(task.get("taskId").stringValue(), jdbc.queryForObject(
                "SELECT head_task_id FROM agent_session_queue WHERE session_id=?", String.class, sessionId));
        restart();
        awaitStatus(task, "SUCCEEDED");
        restart();
        awaitStatus(task, "SUCCEEDED");
        assertEquals(1, requests.get());
        jdbc = currentJdbc();
        assertEquals(1, countTurns(jdbc));
        assertEquals(List.of("TASK_SUCCEEDED"), types(readEvents(subscribe(task, "caller", "4", 200), 0)));
    }

    @Test
    @DisplayName("失败队首放行后续任务，同键重提不再执行")
    void failedHeadReleasesQueue() throws Exception {
        pendingCalls = "{}";
        String body = requestBody(sessionId, "失败");
        JsonNode first = api("tasks", "caller", "fail", body, 202);
        JsonNode next = api("tasks", "caller", "ok", requestBody(sessionId, "继续"), 202);
        awaitStatus(first, "FAILED");
        awaitStatus(next, "SUCCEEDED");
        assertEquals("FAILED", api("tasks", "caller", "fail", body, 200).path("status").stringValue());
        assertEquals(2, requests.get());
    }

    @Test
    @DisplayName("同步等待超时后异步请求仍复用原任务")
    void sharesQueueAcrossSubmissionModes() throws Exception {
        pauseMessage = "等待";
        String body = requestBody(sessionId, pauseMessage);
        api("run", null, null, body, 401);
        CompletableFuture<HttpResponse<String>> sync = startRequest("run", "same", body);
        assertTrue(paused.await(5, TimeUnit.SECONDS));
        JsonNode async = api("tasks", "caller", "same", body, 202);
        assertEquals(202, sync.get().statusCode());
        JsonNode timeout = mapper.readTree(sync.get().body());
        assertEquals(async.get("taskId"), timeout.get("taskId"));
        assertNotEquals(async.get("traceId"), timeout.get("traceId"));
        assertEquals(async.get("taskId"), api("tasks", "caller", "same", body, 202).get("taskId"));
        api("run", "caller", "same", requestBody(sessionId, "改动"), 409);
        release.countDown();
        awaitStatus(async, "SUCCEEDED");
        assertEquals("收到", api("run", "caller", "same", body, 200).path("reply").stringValue());
        assertEquals(1, requests.get());
        assertEquals(2, api("run", "caller", null, body, 200).path("sequenceNo").longValue());
        assertEquals(3, api("run", "caller", null, body, 200).path("sequenceNo").longValue());
    }

    @Test
    @DisplayName("按受理序号分页，重复请求和其他会话不影响游标")
    void pagesHistoryBySequence() throws Exception {
        String path = "sessions/" + sessionId + "/tasks?limit=2";
        api(path, "bad", null, null, 401);
        assertTrue(api(path, "caller", null, null, 200).path("tasks").isEmpty());
        String body = requestBody(sessionId, "历史");
        JsonNode first = api("tasks", "caller", "a", body, 202);
        JsonNode second = api("tasks", "caller", "b", body, 202);
        JsonNode third = api("tasks", "caller", "c", body, 202);
        JsonNode other = api("tasks", "caller", "a", requestBody(sessionId.toLowerCase(), "历史"), 202);
        awaitStatus(other, "SUCCEEDED");
        awaitStatus(third, "SUCCEEDED");
        api("tasks", "caller", "b", body, 200);
        JsonNode page = api(path, "caller", null, null, 200).get("tasks");
        assertEquals(2, page.size());
        assertEquals(first.get("taskId"), page.get(0).get("taskId"));
        assertEquals(second.get("taskId"), page.get(1).get("taskId"));
        JsonNode tail = api(path + "&after=2", "caller", null, null, 200).get("tasks");
        assertEquals(1, tail.size());
        assertEquals(third.get("taskId"), tail.get(0).get("taskId"));
        assertEquals("SUCCEEDED", tail.get(0).get("status").stringValue());
        assertTrue(api(path + "&after=3", "caller", null, null, 200).get("tasks").isEmpty());
    }

    @Test
    @Tag("sandbox")
    @DisplayName("只允许在首次领取之前取消任务")
    void cancelsOnlyBeforeFirstClaim() throws Exception {
        stopScheduling();
        String body = requestBody(sessionId, "撤销");
        JsonNode first = api("tasks", "caller", "first", body, 202);
        JsonNode next = api("tasks", "caller", "next", body, 202);
        JsonNode tail = api("tasks", "caller", "tail", body, 202);
        String cancel = taskPath(first) + "/cancel";
        api(cancel, null, null, "{}", 401);
        api("tasks/absent/cancel", "caller", null, "{}", 404);
        api(cancel, "caller", null, "{}", 200);
        api(cancel, "caller", null, "{}", 409);
        assertEquals("CANCELLED", api("run", "caller", "first", body, 200).get("status").stringValue());
        api(taskPath(tail) + "/cancel", "caller", null, "{}", 200);
        assertEquals(0, requests.get());
        assertEquals(0, sandbox.creations.get());
        restart();
        awaitStatus(next, "SUCCEEDED");
        assertEquals(1, sandbox.creations.get());
        api(taskPath(next) + "/cancel", "caller", null, "{}", 409);
        assertEquals(1, requests.get());
        assertEquals(0, writes.get());
        assertTrue(listSteps(first).isEmpty());
        assertTrue(listSteps(tail).isEmpty());
        JdbcTemplate jdbc = currentJdbc();
        assertEquals(1, countTurns(jdbc));
    }

    @Test
    @DisplayName("取消路径带编码尾空格时按查到的任务编号交接队首，后继只执行一次")
    void advancesQueueWhenCancelPathHasTrailingSpace() throws Exception {
        stopScheduling();
        JsonNode first = api("tasks", "caller", "first", requestBody(sessionId, "撤销"), 202);
        JsonNode next = api("tasks", "caller", "next", requestBody(sessionId, "继续"), 202);
        String cancel = taskPath(first) + "%20/cancel";

        api(cancel, "visitor", null, "{}", 404);
        JsonNode cancelled = api(cancel, "caller", null, "{}", 200);
        assertEquals(first.get("taskId"), cancelled.get("taskId"));
        assertEquals("CANCELLED", cancelled.get("status").stringValue());
        assertEquals(next.get("taskId").stringValue(), currentJdbc().queryForObject(
                "SELECT head_task_id FROM agent_session_queue WHERE session_id=?", String.class, sessionId));
        api(cancel, "caller", null, "{}", 409);

        restart();
        awaitStatus(next, "SUCCEEDED");
        assertTrue(listSteps(first).isEmpty());
        assertEquals(1, requests.get());
        assertEquals(1, countTurns(currentJdbc()));
    }

    /** 取消本测试会话 id 遗留的未启动任务，避免下一次启动时访问错误的模拟服务。 */
    private void cancelPending(String id) throws Exception {
        JsonNode page = api("sessions/" + id + "/tasks", "caller", null, null, 200);
        // 这些任务在关闭调度期间受理，均尚未启动。
        for (JsonNode task : page.get("tasks")) {
            api(taskPath(task) + "/cancel", "caller", null, "{}", 200);
        }
    }

    @Test
    @DisplayName("跨轮复用调用编号时按步骤排序并隐藏凭据")
    void recordsOrderedAttemptsWithoutCredentials() throws Exception {
        String call = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"read_file","arguments":"{}"}}
                ]}}]}
                """;
        pendingCalls = call;
        followingReply = call;
        JsonNode task = run(sessionId, "查两次", null, 200);
        String path = taskPath(task) + "/steps";
        api(path, "bad", null, null, 401);
        api("tasks/missing/steps", "caller", null, null, 404);
        JsonNode steps = api(path, "caller", null, null, 200).get("steps");
        assertEquals(5, steps.size());
        assertEquals(1, steps.get(1).get("roundNo").intValue());
        assertEquals(2, steps.get(3).get("roundNo").intValue());
        assertNotEquals(steps.get(1).get("operationId"), steps.get(3).get("operationId"));
        assertEquals("a", steps.get(1).get("callId").stringValue());
        assertEquals("a", steps.get(3).get("callId").stringValue());
        assertEquals(5, steps.get(4).get("stepNo").intValue());
        assertFalse(steps.toString().contains("Authorization"));
        assertFalse(steps.toString().contains("Bearer"));
    }

    @Test
    @DisplayName("登记或结束步骤失败时从最后提交的检查点恢复")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void stopsAtFailedJournalTransaction() throws Exception {
        JdbcTemplate jdbc = currentJdbc();
        String trigger = "step_" + sessionId.replace("-", "");
        // 第一个任务在登记前停止，第二个任务在取得结果后回滚。
        for (String action : List.of("INSERT", "UPDATE")) {
            String id = sessionId + action;
            int previous = requests.get();
            JsonNode task;
            jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE " + action + " ON agent_task_step FOR EACH ROW "
                    + "BEGIN IF (SELECT session_id FROM agent_task WHERE task_id=NEW.task_id)='" + id + "' "
                    + "THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
            try {
                task = api("tasks", "caller", "test", requestBody(id, "停止"), 202);
                awaitStatus(task, "RUNNING");
                stopScheduling();
                jdbc = currentJdbc();
                JsonNode attempts = api(taskPath(task) + "/steps", "caller", null, null, 200);
                int expected = action.equals("INSERT") ? 0 : 1;
                assertEquals(expected, attempts.path("steps").size());
                assertEquals(previous + expected, requests.get());
                assertEquals(expected == 0 ? "PREPARE" : "CALL_MODEL",
                        awaitStatus(task, "RUNNING").get("phase").stringValue());
            } finally {
                jdbc.execute("DROP TRIGGER " + trigger);
            }
            restart();
            JsonNode result = awaitStatus(task, "SUCCEEDED");
            assertEquals(action.equals("UPDATE"), result.get("unconfirmedCost").booleanValue());
            assertEquals(action.equals("INSERT") ? 1 : 2, listSteps(task).size());
            jdbc = currentJdbc();
        }
    }

    @Test
    @DisplayName("同步入口在文件写入前返回待批，重启关闭开关和幂等重提仍需原所有者批准")
    void waitsForFileApproval() throws Exception {
        approvals = true;
        restart();
        planFile("周二练习并发");
        String body = requestBody(sessionId, "保存计划");
        JsonNode task = api("run", "caller", "approval", body, 202);
        assertEquals("WAITING_APPROVAL", task.path("status").asString());
        assertFalse(Files.exists(planPath(sessionId)));
        assertEquals(1, listSteps(task).size());
        assertEquals(1, requests.get());
        String path = taskPath(task) + "/approvals/" + task.get("approvalId").stringValue();
        JsonNode detail = api(path, "caller", null, null, 200);
        assertEquals("周二练习并发", detail.at("/preview/content").asString());
        assertEquals(task.get("approvalDeadline"), detail.get("deadline"));
        api(path, "visitor", null, null, 404);
        api(path, "manager", null, null, 401);
        approvals = false;
        restart();
        JsonNode again = api("tasks", "caller", "approval", body, 202);
        assertEquals(task.get("approvalId"), again.get("approvalId"));
        assertEquals(task.get("approvalDeadline"), again.get("approvalDeadline"));
        assertEquals(task.get("sequenceNo"), again.get("sequenceNo"));
        String decision = "{\"decision\":\"APPROVE\"}";
        api(path + "/decision", "visitor", null, decision, 404);
        api(path + "/decision", "manager", null, decision, 401);
        api(path + "/decision", "caller", null, decision, 200);
        api(path + "/decision", "caller", null, decision, 409);
        awaitStatus(task, "SUCCEEDED");
        assertEquals("周二练习并发", Files.readString(planPath(sessionId)));
        assertEquals(2, requests.get());
        assertEquals(3, listSteps(task).size());
    }

    private String approvalPath(JsonNode task) {
        return taskPath(task) + "/approvals/" + task.get("approvalId").stringValue();
    }

    private JsonNode decide(JsonNode task, String decision) throws Exception {
        return api(approvalPath(task) + "/decision", "caller", null,
                mapper.createObjectNode().put("decision", decision).toString(), 200);
    }

    private HttpResponse<InputStream> subscribe(JsonNode task, String key, String cursor, int status) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint.resolve("/agent/" + taskPath(task) + "/events"))
                .header("X-API-Key", key).timeout(Duration.ofSeconds(10));
        if (cursor != null) {
            builder.header("Last-Event-ID", cursor);
        }
        HttpResponse<InputStream> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        streams.add(response.body());
        assertEquals(status, response.statusCode());
        if (status == 200) {
            assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("text/event-stream"));
        } else {
            response.body().close();
        }
        return response;
    }

    /** 同时检查 SSE 帧编号和 JSON 编号。按指定数量断线，传 0 时一直读取到服务端关闭。 */
    private List<JsonNode> readEvents(HttpResponse<InputStream> response, int count) throws IOException {
        List<JsonNode> events = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            String id = null;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("id:")) {
                    id = line.substring(3).strip();
                } else if (line.startsWith("data:")) {
                    JsonNode event = mapper.readTree(line.substring(5));
                    assertEquals(event.path("eventId").asString(), id);
                    assertFalse(event.path("timestamp").isMissingNode());
                    assertFalse(event.path("message").asString().isBlank());
                    events.add(event);
                    id = null;
                    if (events.size() == count) {
                        break;
                    }
                }
            }
        }
        return events;
    }

    private List<String> types(List<JsonNode> events) {
        return events.stream().map(event -> event.path("eventType").asString()).toList();
    }

    @Test
    @Timeout(45)
    @DisplayName("事件 5 断线并重启，重连只读，普通 HTTP 批准后从 6 接续至 11，历史与实时完全一致")
    void replaysApprovalTimeline() throws Exception {
        planFile("周一复习集合");
        run(sessionId, "初始文件", null, 200);
        approvals = true;
        heartbeat = "150ms";
        restart();
        planFile("周二练习并发");
        JsonNode task = api("tasks", "caller", "sse", requestBody(sessionId, "更改私密计划"), 202);
        List<JsonNode> first = readEvents(subscribe(task, "caller", null, 200), 5);
        assertEquals(List.of("TASK_ACCEPTED", "TASK_STARTED", "MODEL_STARTED", "MODEL_COMPLETED",
                "APPROVAL_REQUIRED"), types(first));
        assertFalse(first.getLast().hasNonNull("attemptNo"));
        JsonNode waiting = awaitStatus(task, "WAITING_APPROVAL");
        assertEquals(waiting.get("approvalId"), first.getLast().get("approvalId"));
        JsonNode preview = api(approvalPath(waiting), "caller", null, null, 200).get("preview");
        assertEquals("周一复习集合", preview.path("original").asString());
        assertEquals("- 周一复习集合\n+ 周二练习并发\n", preview.path("diff").asString());
        restart();
        try (InputStream idle = subscribe(task, "caller", "5", 200).body()) {
            assertEquals(':', idle.read());
        }
        assertEquals("周一复习集合", Files.readString(planPath(sessionId)));
        assertEquals(1, listSteps(task).size());
        HttpResponse<InputStream> live = subscribe(task, "caller", "5", 200);
        HttpResponse<InputStream> replay = subscribe(task, "caller", null, 200);
        decide(waiting, "APPROVE");
        List<JsonNode> tail = readEvents(live, 0);
        assertEquals(List.of("APPROVAL_DECIDED", "TOOL_STARTED", "TOOL_COMPLETED",
                "MODEL_STARTED", "MODEL_COMPLETED", "TASK_SUCCEEDED"), types(tail));
        assertEquals(6, tail.getFirst().get("eventId").intValue());
        first.addAll(tail);
        assertEquals(first, readEvents(replay, 0));
        assertEquals(first, readEvents(subscribe(task, "caller", null, 200), 0));
        assertTrue(readEvents(subscribe(task, "caller", "11", 200), 0).isEmpty());
        assertEquals("周二练习并发", Files.readString(planPath(sessionId)));
        assertEquals(3, listSteps(task).size());
        assertEquals("SUCCEEDED", tail.getLast().path("status").asString());
        assertEquals(11, currentJdbc().queryForObject("SELECT COUNT(*) FROM agent_task_event WHERE task_id=?",
                Integer.class, task.path("taskId").asString()));
        for (String secret : List.of("周一复习集合", "周二练习并发", "更改私密计划", "plan.md", "caller", "收到")) {
            assertFalse(first.toString().contains(secret), "事件不应含有测试数据");
        }
    }

    private JsonNode waitForApproval(JsonNode task) throws Exception {
        return awaitStatus(task, "WAITING_APPROVAL");
    }

    private long fileWrites() {
        return sandbox.calls.stream().filter(call -> call.endsWith("/WRITE")).count();
    }

    private JsonNode history(JsonNode task) throws Exception {
        return api(taskPath(task) + "/approvals", "caller", null, null, 200);
    }

    @Test
    @DisplayName("时间和读取免审，同轮覆盖、新建、远端 read 分别暂停，参数脱敏，其他会话独立推进")
    void approvesOneAttemptAtATime() throws Exception {
        planFile("旧文");
        run(sessionId, "建立原文件", null, 200);
        approvals = true;
        restart();
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"t","type":"function","function":{"name":"current_time","arguments":"{}"}},
                {"id":"r","type":"function","function":{"name":"read_file","arguments":"{\\"path\\":\\"plan.md\\"}"}},
                {"id":"w","type":"function","function":{"name":"write_file",\
                "arguments":"{\\"path\\":\\"plan.md\\",\\"content\\":\\"覆盖\\"}"}},
                {"id":"n","type":"function","function":{"name":"write_file",\
                "arguments":"{\\"path\\":\\"new.txt\\",\\"content\\":\\"新增\\"}"}},
                {"id":"m","type":"function","function":{"name":"mcp_note_read",\
                "arguments":"{\\"id\\":7,\\"nested\\":[{\\"token\\":\\"hidden-value\\"}]}"}}]}}]}
                """;
        JsonNode task = waitForApproval(api("tasks", "caller", "multiple", requestBody(sessionId, "依次执行"), 202));
        assertEquals(3, listSteps(task).size());
        assertEquals(1, fileWrites());
        assertEquals("旧文", Files.readString(planPath(sessionId)));
        JsonNode next = api("tasks", "caller", "next", requestBody(sessionId, "同会话"), 202);
        run(sessionId + "-other", "其他会话", null, 200);
        awaitStatus(next, "PENDING");
        String historyPath = taskPath(task) + "/approvals";
        api(historyPath, "visitor", null, null, 404);
        api(historyPath, "manager", null, null, 401);

        decide(task, "APPROVE");
        JsonNode create = waitForApproval(task);
        assertNotEquals(task.get("approvalId"), create.get("approvalId"));
        assertEquals("覆盖", Files.readString(planPath(sessionId)));
        Path created = planPath(sessionId).resolveSibling("new.txt");
        assertFalse(Files.exists(created));
        decide(create, "APPROVE");
        JsonNode remote = waitForApproval(task);
        assertEquals("新增", Files.readString(created));
        assertEquals(0, writes.get());
        JsonNode preview = api(approvalPath(remote), "caller", null, null, 200).get("preview");
        assertEquals("note.read", preview.path("originalName").asString());
        assertEquals("note.read", preview.path("description").asString());
        assertEquals(7, preview.at("/arguments/id").intValue());
        assertFalse(preview.toString().contains("hidden-value"));
        decide(remote, "APPROVE");
        awaitStatus(task, "SUCCEEDED");
        awaitStatus(next, "SUCCEEDED");
        assertEquals(3, fileWrites());
        assertEquals(1, writes.get());
        assertEquals(3, history(task).size());
        assertFalse(history(task).toString().contains("hidden-value"));
        assertFalse(readEvents(subscribe(task, "caller", null, 200), 0).toString().contains("hidden-value"));
    }

    @Test
    @DisplayName("新建变覆盖时作废原批准，展示新差异，拒绝或取消不写文件并放行下一任务")
    void replacesObsoleteApprovalAndCancels() throws Exception {
        approvals = true;
        restart();
        planFile("拟更新");
        JsonNode first = waitForApproval(api("run", "caller", null, requestBody(sessionId, "创建"), 202));
        Path file = planPath(sessionId);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "另一个版本");
        decide(first, "APPROVE");
        JsonNode second = waitForApproval(first);
        assertNotEquals(first.get("approvalId"), second.get("approvalId"));
        JsonNode detail = api(approvalPath(second), "caller", null, null, 200);
        assertEquals("另一个版本", detail.at("/preview/original").asString());
        assertEquals("INVALIDATED", history(first).at("/0/status").asString());
        assertEquals("APPROVE", history(first).at("/0/decision").asString());
        assertEquals("CANCELLED", decide(second, "REJECT").path("status").asString());
        assertEquals(1, requests.get());
        List<JsonNode> events = readEvents(subscribe(first, "caller", null, 200), 0);
        assertEquals(List.of("APPROVAL_DECIDED", "TASK_CANCELLED"), types(events.subList(events.size() - 2, events.size())));
        assertFalse(types(events).contains("TOOL_STARTED"));

        planFile("取消");
        JsonNode cancel = waitForApproval(api("run", "caller", null, requestBody(sessionId, "覆盖"), 202));
        JsonNode next = api("tasks", "caller", "continue", requestBody(sessionId, "继续"), 202);
        api(taskPath(cancel) + "/cancel", "caller", null, "", 200);
        awaitStatus(next, "SUCCEEDED");
        assertEquals("CANCELLED", history(cancel).at("/0/status").asString());
        assertEquals(3, requests.get());
        assertEquals(0, fileWrites());
        assertEquals("另一个版本", Files.readString(file));
    }

    @Test
    @DisplayName("审批截止时间跨停机不变，过期后拒绝迟到决定并释放队首")
    void expiresWithoutExtendingDeadline() throws Exception {
        approvals = true;
        approvalTimeout = "2s";
        restart();
        planFile("超时");
        String body = requestBody(sessionId, "限时");
        JsonNode task = waitForApproval(api("tasks", "caller", "timeout", body, 202));
        JsonNode again = api("tasks", "caller", "timeout", body, 202);
        assertEquals(task.get("approvalDeadline"), again.get("approvalDeadline"));
        JsonNode next = api("tasks", "caller", "later", requestBody(sessionId, "稍后"), 202);
        stopScheduling();
        awaitCondition(() -> Boolean.TRUE.equals(currentJdbc().queryForObject(
                "SELECT deadline <= CURRENT_TIMESTAMP(6) FROM agent_task_approval WHERE approval_id=?",
                Boolean.class, task.path("approvalId").asString())));
        approvalTimeout = "1h";
        restart();
        assertTrue(awaitStatus(task, "FAILED").get("error").asString().contains("超时"));
        JsonNode expired = history(task).get(0);
        assertEquals(task.get("approvalDeadline"), expired.get("deadline"));
        assertEquals("EXPIRED", expired.path("status").asString());
        api(approvalPath(task) + "/decision", "caller", null, "{\"decision\":\"APPROVE\"}", 409);
        awaitStatus(next, "SUCCEEDED");
        assertFalse(Files.exists(planPath(sessionId)));
        assertEquals(0, fileWrites());
    }

    @Test
    @DisplayName("相反决定并发提交只有一个成功，重复操作不能产生第二次尝试")
    void settlesApprovalOnce() throws Exception {
        approvals = true;
        restart();
        planFile("仅一次");
        JsonNode task = waitForApproval(api("run", "caller", null, requestBody(sessionId, "并发"), 202));
        String path = approvalPath(task) + "/decision";
        CompletableFuture<HttpResponse<String>> approve = client.sendAsync(
                buildRequest(path, "caller", null, "{\"decision\":\"APPROVE\"}"), HttpResponse.BodyHandlers.ofString());
        CompletableFuture<HttpResponse<String>> reject = client.sendAsync(
                buildRequest(path, "caller", null, "{\"decision\":\"REJECT\"}"), HttpResponse.BodyHandlers.ofString());
        boolean approved = approve.get(5, TimeUnit.SECONDS).statusCode() == 200;
        assertEquals(approved ? 409 : 200, reject.get(5, TimeUnit.SECONDS).statusCode());
        assertEquals(approved ? 200 : 409, approve.join().statusCode());
        awaitStatus(task, approved ? "SUCCEEDED" : "CANCELLED");
        assertEquals(approved ? 1 : 0, fileWrites());
        assertEquals(1, history(task).size());
        assertEquals(approved ? "APPROVE" : "REJECT", history(task).at("/0/decision").asString());
    }

    @Test
    @DisplayName("审批关闭仍可回放，游标错误返回 400，首连和重连均核验会话归属")
    @Timeout(45)
    void protectsTimelineAndReportsUsage() throws Exception {
        failures.add(408);
        planTool("read_file", mapper.createObjectNode());
        JsonNode task = api("tasks", "caller", "usage", requestBody(sessionId, "不要公开此消息"), 202);
        JsonNode result = awaitStatus(task, "SUCCEEDED");
        for (String cursor : new String[]{null, "1"}) {
            subscribe(task, "invalid", cursor, 401);
            subscribe(task, "visitor", cursor, 404);
            subscribe(task, "manager", cursor, 401);
        }
        subscribe(task, "visitor", "bad", 404);
        for (String cursor : List.of("x", "-1", "1.5", "1000", "9999999999999999999")) {
            subscribe(task, "caller", cursor, 400);
        }
        List<JsonNode> events = readEvents(subscribe(task, "caller", null, 200), 0);
        assertEquals(List.of("TASK_ACCEPTED", "TASK_STARTED", "MODEL_STARTED", "RETRY_SCHEDULED",
                "MODEL_STARTED", "MODEL_COMPLETED", "TOOL_STARTED", "TOOL_FAILED", "MODEL_STARTED",
                "MODEL_COMPLETED", "TASK_SUCCEEDED"), types(events));
        assertEquals(events.subList(3, events.size()), readEvents(subscribe(task, "caller", "3", 200), 0));
        JsonNode retry = events.get(3);
        assertTrue(retry.path("message").asString().contains("200"));
        assertEquals("PENDING", retry.get("status").asString());
        assertTrue(retry.at("/usage/inputTokens").isNull());
        assertTrue(retry.at("/usage/unconfirmedCost").booleanValue());
        JsonNode steps = listSteps(task);
        for (int i = 0; i < steps.size(); i++) {
            JsonNode event = events.get(2 + i * 2);
            for (String field : List.of("roundNo", "stepNo", "attemptNo")) {
                assertEquals(steps.get(i).get(field), event.get(field));
            }
        }
        JsonNode totals = events.getLast().get("usage");
        assertEquals(result.get("inputTokens"), totals.get("inputTokens"));
        assertEquals(result.get("outputTokens"), totals.get("outputTokens"));
        assertTrue(totals.get("cost").isNull());
        assertTrue(totals.get("estimated").booleanValue());
        assertTrue(totals.get("unconfirmedCost").booleanValue());
        assertEquals(totals.get("inputTokens").longValue(), events.get(5).at("/usage/inputTokens").longValue()
                + events.get(9).at("/usage/inputTokens").longValue());
        assertTrue(events.get(7).hasNonNull("durationMs"));
        assertFalse(events.toString().contains("不要公开此消息"));
    }

    @Test
    @DisplayName("编辑待批参数、远端定义或会话归属都不能放行原批准，无法安全预览时交接队首")
    void invalidatesArgumentsDefinitionAndOwner() throws Exception {
        approvals = true;
        restart();
        planFile("初稿");
        JsonNode task = waitForApproval(api("run", "caller", null, requestBody(sessionId, "修改草稿"), 202));
        currentJdbc().update("""
                UPDATE agent_task SET checkpoint_json = JSON_SET(checkpoint_json,
                  '$.reply.message.toolCalls[0].argumentsJson', ?) WHERE task_id=?
                """, "{\"path\":\"plan.md\",\"content\":\"新稿\"}", task.get("taskId").asString());
        decide(task, "APPROVE");
        JsonNode replaced = waitForApproval(task);
        assertNotEquals(task.get("approvalId"), replaced.get("approvalId"));
        assertEquals("新稿", api(approvalPath(replaced), "caller", null, null, 200).at("/preview/content").asString());
        decide(replaced, "REJECT");
        requestRemoteCall();
        JsonNode remote = waitForApproval(api("run", "caller", null, requestBody(sessionId, "远端"), 202));
        changeSchema = true;
        decide(remote, "APPROVE");
        awaitStatus(remote, "FAILED");
        assertEquals("INVALIDATED", history(remote).at("/0/status").asString());
        assertEquals(0, writes.get());
        changeSchema = false;
        planFile("含路径 /home/private/data");
        JsonNode unsafe = api("tasks", "caller", "unsafe", requestBody(sessionId, "安全拒绝"), 202);
        awaitStatus(unsafe, "FAILED");
        assertTrue(history(unsafe).isEmpty());
        assertEquals(1, listSteps(unsafe).size());
        planFile("权限变动");
        JsonNode lost = waitForApproval(api("run", "caller", null, requestBody(sessionId, "失去权限"), 202));
        currentJdbc().update("UPDATE agent_session_owner SET owner_id='bob' WHERE session_id=?", sessionId);
        api(approvalPath(lost), "caller", null, null, 404);
        api(approvalPath(lost), "visitor", null, null, 404);
        awaitCondition(() -> "FAILED".equals(currentJdbc().queryForObject(
                "SELECT status FROM agent_task WHERE task_id=?", String.class, lost.get("taskId").asString())));
        assertNull(currentJdbc().queryForObject("SELECT head_task_id FROM agent_session_queue WHERE session_id=?",
                String.class, sessionId));
        assertEquals(0, fileWrites());
    }

    @Test
    @Timeout(45)
    @DisplayName("远端结果不明保持订阅，管理员允许重试后原操作必须重新审批")
    void requiresFreshApprovalAfterResolution() throws Exception {
        approvals = true;
        restart();
        dropBeforeWrite = true;
        requestRemoteCall();
        JsonNode first = waitForApproval(api("run", "caller", null, requestBody(sessionId, "写入远端"), 202));
        decide(first, "APPROVE");
        awaitStatus(first, "UNKNOWN");
        restart();
        awaitStatus(first, "UNKNOWN");
        HttpResponse<InputStream> live = subscribe(first, "caller", null, 200);
        String retry = attachAttempt(first, """
                {"decision":"RETRY","reason":"已核实未执行","notExecuted":true,"executionStopped":true,"safeToRetry":true}
                """);
        dropBeforeWrite = false;
        api(taskPath(first) + "/resolve", "manager", null, retry, 200);
        JsonNode second = waitForApproval(first);
        assertNotEquals(first.get("approvalId"), second.get("approvalId"));
        assertEquals(0, writes.get());
        assertEquals(2, listSteps(first).size());
        assertEquals(2, history(first).at("/1/attemptNo").intValue());
        decide(second, "APPROVE");
        awaitStatus(first, "SUCCEEDED");
        JsonNode steps = listSteps(first);
        assertEquals(steps.get(1).get("operationId"), steps.get(2).get("operationId"));
        assertEquals(1, writes.get());
        List<JsonNode> events = readEvents(live, 0);
        assertEquals(List.of("RESOLUTION_REQUIRED", "RESOLUTION_COMPLETED", "APPROVAL_REQUIRED",
                "APPROVAL_DECIDED", "TOOL_STARTED"), types(events.subList(7, 12)));
        assertEquals(2, events.get(11).get("attemptNo").intValue());
        assertEquals(second.get("approvalId"), events.get(11).get("approvalId"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    @DisplayName("批准后未登记就重启可沿用复核，回执已提交但步骤回滚时只补结果")
    void restoresApprovedAttemptAndReceipt() throws Exception {
        approvals = true;
        restart();
        planFile("已核验");
        JsonNode task = waitForApproval(api("run", "caller", null, requestBody(sessionId, "保存"), 202));
        stopScheduling();
        assertEquals("PENDING", decide(task, "APPROVE").path("status").asString());
        assertEquals(1, listSteps(task).size());
        assertEquals(0, fileWrites());
        String trigger = "approved_" + sessionId.replace("-", "");
        currentJdbc().execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_task_step FOR EACH ROW "
                + "BEGIN IF NEW.task_id='" + task.path("taskId").asString() + "' AND NEW.step_no=2 "
                + "THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        try {
            restart();
            awaitCondition(() -> fileWrites() == 1);
            stopScheduling();
        } finally {
            currentJdbc().execute("DROP TRIGGER " + trigger);
        }
        assertEquals("已核验", Files.readString(planPath(sessionId)));
        assertEquals("RUNNING", listSteps(task).at("/1/status").asString());
        restart();
        awaitStatus(task, "SUCCEEDED");
        assertEquals(1, fileWrites());
        assertEquals(1, history(task).size());
        assertEquals(2, requests.get());
        List<String> events = types(readEvents(subscribe(task, "caller", "5", 200), 0));
        assertEquals(List.of("APPROVAL_DECIDED", "TOOL_STARTED", "TOOL_COMPLETED",
                "MODEL_STARTED", "MODEL_COMPLETED", "TASK_SUCCEEDED"), events);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    @DisplayName("批准写入后的回执事务失败进入 UNKNOWN，重启后管理员补录不会重写")
    void confirmsApprovedWriteWithoutReplay() throws Exception {
        approvals = true;
        restart();
        planFile("仅写一次");
        JsonNode task = waitForApproval(api("run", "caller", null, requestBody(sessionId, "写计划"), 202));
        String trigger = "lost_" + sessionId.replace("-", "");
        currentJdbc().execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_sandbox FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND NEW.write_task IS NOT NULL "
                + "THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        try {
            decide(task, "APPROVE");
            awaitStatus(task, "UNKNOWN");
        } finally {
            currentJdbc().execute("DROP TRIGGER " + trigger);
        }
        restart();
        awaitStatus(task, "UNKNOWN");
        assertEquals("仅写一次", Files.readString(planPath(sessionId)));
        String confirmation = attachAttempt(task, """
                {"decision":"CONFIRM","reason":"核对写入","result":"已保存"}
                """);
        api(taskPath(task) + "/resolve", "manager", null, confirmation, 200);
        awaitStatus(task, "SUCCEEDED");
        assertEquals(1, fileWrites());
        assertEquals(1, history(task).size());
        assertEquals("CONFIRM", listSteps(task).at("/1/decision").asString());
    }

    @Test
    @Timeout(45)
    @DisplayName("存量终态任务仍能读取详情和步骤，订阅不会创建或推断历史事件")
    void doesNotInventOldEvents() throws Exception {
        String id = UUID.randomUUID().toString();
        currentJdbc().update("INSERT INTO agent_session_owner(session_id,owner_id) VALUES (?, 'alice')", sessionId);
        currentJdbc().update("""
                INSERT INTO agent_task(task_id,submission_trace_id,session_id,sequence_no,request_json,status)
                VALUES (?,?,?,1,'{}','CANCELLED')
                """, id, UUID.randomUUID().toString(), sessionId);
        JsonNode task = api("tasks/" + id, "caller", null, null, 200);
        assertEquals("CANCELLED", task.path("status").asString());
        assertTrue(listSteps(task).isEmpty());
        assertTrue(readEvents(subscribe(task, "caller", null, 200), 0).isEmpty());
        assertEquals(0, currentJdbc().queryForObject("SELECT COUNT(*) FROM agent_task_event WHERE task_id=?",
                Integer.class, id));
    }

    @Test
    @Timeout(45)
    @DisplayName("排队期间默认约十五秒收到无编号心跳，另一端断开不影响取消和游标补收")
    void keepsPendingStreamAlive() throws Exception {
        stopScheduling();
        JsonNode pending = api("tasks", "caller", "pulse", requestBody(sessionId, "保持连接"), 202);
        List<JsonNode> initial = readEvents(subscribe(pending, "caller", null, 200), 1);
        assertEquals(List.of("TASK_ACCEPTED"), types(initial));
        long start = System.nanoTime();
        HttpResponse<InputStream> idle = subscribe(pending, "caller", "1", 200);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(idle.body(), StandardCharsets.UTF_8))) {
            assertEquals(": keep-alive", reader.readLine());
            assertEquals("", reader.readLine());
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(elapsed >= 14_500 && elapsed < 22_000, Long.toString(elapsed));
            api(taskPath(pending) + "/cancel", "caller", null, "", 200);
            assertEquals("id: 2", reader.readLine());
            assertTrue(reader.readLine().contains("TASK_CANCELLED"));
            assertEquals("", reader.readLine());
            assertNull(reader.readLine());
        }
        List<JsonNode> tail = readEvents(subscribe(pending, "caller", "1", 200), 0);
        assertEquals(List.of("TASK_CANCELLED"), types(tail));
        assertEquals(2, tail.getFirst().get("eventId").intValue());
        assertEquals(0, requests.get());
    }

    @Test
    @DisplayName("受理时固定策略和时限，切换配置后两个入口均复用同一任务")
    void fixesApprovalPolicyAtAcceptance() throws Exception {
        stopScheduling();
        planFile("无需审批");
        String body = requestBody(sessionId, "原任务");
        JsonNode original = api("tasks", "caller", "old", body, 202);
        approvals = true;
        approvalTimeout = "7m";
        restart();
        awaitStatus(original, "SUCCEEDED");
        JsonNode repeated = api("run", "caller", "old", body, 200);
        assertEquals(original.get("taskId"), repeated.get("taskId"));
        assertTrue(history(original).isEmpty());
        stopScheduling();
        planFile("需要审批");
        String second = requestBody(sessionId, "新任务");
        JsonNode queued = api("tasks", "caller", "new", second, 202);
        approvals = false;
        approvalTimeout = "1s";
        restart();
        JsonNode waiting = waitForApproval(queued);
        assertEquals(420, currentJdbc().queryForObject("""
                SELECT TIMESTAMPDIFF(SECOND, requested_at, deadline) FROM agent_task_approval WHERE approval_id=?
                """, Integer.class, waiting.get("approvalId").asString()));
        assertEquals(waiting.get("approvalId"), api("run", "caller", "new", second, 202).get("approvalId"));
        assertEquals("无需审批", Files.readString(planPath(sessionId)));
        decide(waiting, "REJECT");
        planFile("新配置");
        run(sessionId, "按当前开关执行", null, 200);
        assertEquals("新配置", Files.readString(planPath(sessionId)));
    }

    @Test
    @DisplayName("原文含认证信息时禁止预览和覆盖，不把敏感内容写入事件或审批摘要")
    void protectsSensitiveOriginal() throws Exception {
        run(sessionId, "先建立归属", null, 200);
        approvals = true;
        restart();
        Path file = planPath(sessionId);
        Files.createDirectories(file.getParent());
        String privateText = "Authorization: Bearer example-secret-value";
        Files.writeString(file, privateText);
        planFile("不应写入");
        JsonNode task = api("tasks", "caller", "protected", requestBody(sessionId, "修改计划"), 202);
        awaitStatus(task, "FAILED");
        assertTrue(history(task).isEmpty());
        assertEquals(0, fileWrites());
        assertEquals(privateText, Files.readString(file));
        assertEquals(0, currentJdbc().queryForObject("""
                SELECT COUNT(*) FROM agent_task_event WHERE task_id=?
                  AND CONCAT_WS(' ',message,tool_name,usage_json) REGEXP 'example-secret-value|不应写入|修改计划|plan.md'
                """, Integer.class, task.get("taskId").asString()));
    }

    /** 通过同一个模型协议发送内置工具，不向业务接口公开沙箱编号。 */
    private void planFile(String text) {
        ObjectNode args = mapper.createObjectNode().put("path", "plan.md");
        if (text != null) {
            args.put("content", text);
        }
        planTool(text == null ? "read_file" : "write_file", args);
    }

    private void planTool(String name, ObjectNode args) {
        ObjectNode response = mapper.createObjectNode();
        ObjectNode call = response.putArray("choices").addObject().putObject("message").put("role", "assistant")
                .putArray("tool_calls").addObject().put("id", "note").put("type", "function");
        call.putObject("function").put("name", name).put("arguments", args.toString());
        pendingCalls = response.toString();
    }

    private Path planPath(String session) {
        return workspace.resolve("sessions").resolve(HexFormat.of().formatHex(session.getBytes(StandardCharsets.UTF_8)))
                .resolve("plan.md");
    }

    private String instance(String session) {
        return currentJdbc().queryForObject("SELECT sandbox_id FROM agent_session_sandbox WHERE session_id=?",
                String.class, session);
    }

    private void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(realSandbox ? 45 : 10);
        while (System.nanoTime() < limit) {
            if (condition.getAsBoolean()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(30);
        }
        assertTrue(condition.getAsBoolean());
    }

    @Test
    @Tag("sandbox")
    @DisplayName("跨入口复用实例，大小写会话分别保存文件，越权不能接管")
    void sandboxReusesOnlySameSession() throws Exception {
        planFile("已确认");
        JsonNode first = api("run", "caller", "write", requestBody(sessionId, "写"), 200);
        String id = instance(sessionId);
        assertFalse(first.toString().contains(id));
        planFile(null);
        JsonNode next = api("tasks", "caller", "read", requestBody(sessionId, "读"), 202);
        awaitStatus(next, "SUCCEEDED");
        assertEquals(id, instance(sessionId));
        assertEquals(List.of(id + "/WRITE", id + "/READ"), sandbox.calls);
        assertTrue(lastInput.toString().contains("已确认"));
        assertFalse(lastInput.toString().contains(id));
        String second = sessionId.toLowerCase(java.util.Locale.ROOT);
        planFile("另一个版本");
        run(second, "写", null, 200);
        assertNotEquals(id, instance(second));
        assertEquals("已确认", Files.readString(planPath(sessionId)));
        assertEquals("另一个版本", Files.readString(planPath(second)));
        api("tasks", "visitor", "read", requestBody(sessionId, "读"), 404);
        assertEquals(2, sandbox.creations.get());
        assertEquals(id, instance(sessionId));
    }

    @Test
    @Tag("sandbox")
    @DisplayName("沙箱不可用仅重试两次，隔离拒绝不重试，纯对话和写入均不请求模型")
    void sandboxFailsClosedBeforeChat() throws Exception {
        for (boolean offline : List.of(true, false)) {
            sandbox.offline = offline;
            sandbox.unsafe = !offline;
            int before = sandbox.attempts.get();
            run(sessionId + offline, "对话", null, 502);
            planFile("不应写入");
            JsonNode failed = run(sessionId + offline + "B", "写", null, 502);
            assertEquals("FAILED", awaitStatus(failed, "FAILED").path("status").stringValue());
            assertEquals(offline ? 6 : 2, sandbox.attempts.get() - before);
            assertFalse(Files.exists(planPath(sessionId + offline + "B")));
            assertEquals(0, requests.get());
            assertTrue(sandbox.calls.isEmpty());
        }
    }

    @Test
    @Tag("sandbox")
    @DisplayName("创建响应丢失时只按原标识查询，清理失败且未确认停用时不重建")
    void sandboxReconcilesBeforeReplacement() throws Exception {
        sandbox.loseCreate = true;
        sandbox.hideInstances = true;
        JsonNode task = api("tasks", "caller", "first", requestBody(sessionId, "创建"), 202);
        awaitCondition(() -> sandbox.creations.get() == 1);
        awaitStatus(task, "PENDING");
        assertEquals(0, requests.get());
        run(sessionId + "B", "独立会话", null, 200);
        assertEquals(2, sandbox.creations.get());
        sandbox.dirty = true;
        sandbox.refuseDelete = true;
        sandbox.hideInstances = false;
        awaitStatus(task, "SUCCEEDED");
        String first = instance(sessionId);
        JsonNode next = api("tasks", "caller", "next", requestBody(sessionId, "交接"), 202);
        awaitCondition(() -> currentJdbc().queryForObject(
                "SELECT started FROM agent_task WHERE task_id=?", Boolean.class, next.get("taskId").stringValue()));
        assertEquals(2, sandbox.creations.get());
        assertEquals(2, requests.get());
        sandbox.dirty = false;
        sandbox.refuseDelete = false;
        awaitStatus(next, "SUCCEEDED");
        assertNotEquals(first, instance(sessionId));
        assertEquals(3, sandbox.creations.get());
    }

    @Test
    @Tag("sandbox")
    @DisplayName("重启重连原实例，空闲回收后保留文件和历史且不重复写入")
    void sandboxReconnectsAndExpires() throws Exception {
        planFile("重启后仍可读");
        run(sessionId, "记住：写入前一项", null, 200);
        String id = instance(sessionId);
        restart();
        planFile(null);
        run(sessionId, "重连", null, 200);
        assertEquals(id, instance(sessionId));
        assertTrue(lastInput.toString().contains("写入前一项"));
        idle = "1s";
        interval = "300ms";
        restart();
        awaitCondition(() -> currentJdbc().queryForObject(
                "SELECT COUNT(*) FROM agent_session_sandbox WHERE session_id=?", Integer.class, sessionId) == 0);
        planFile(null);
        run(sessionId, "回收后重建", null, 200);
        assertNotEquals(id, instance(sessionId));
        assertTrue(lastInput.toString().contains("重启后仍可读"));
        assertTrue(lastInput.toString().contains("本会话的长期记忆"));
        assertTrue(lastInput.toString().contains("写入前一项"));
        assertEquals(1L, sandbox.calls.stream().filter(call -> call.endsWith("/WRITE")).count());
        assertEquals(3, countTurns(currentJdbc()));
    }

    @Test
    @Tag("sandbox")
    @DisplayName("文件已保存但写入回执登记失败时只阻塞本会话，补录后不重写")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void sandboxConfirmsOnlyOnce() throws Exception {
        String trigger = "receipt_" + sessionId.replace("-", "");
        currentJdbc().execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_sandbox FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND NEW.write_task IS NOT NULL "
                + "THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        JsonNode task;
        try {
            planFile("仅一次");
            task = run(sessionId, "回执丢失", null, 202);
        } finally {
            currentJdbc().execute("DROP TRIGGER " + trigger);
        }
        assertEquals("仅一次", Files.readString(planPath(sessionId)));
        assertEquals("UNKNOWN", task.path("status").stringValue());
        JsonNode next = api("tasks", "caller", "next", requestBody(sessionId, "等待"), 202);
        run(sessionId + "B", "独立", null, 200);
        awaitStatus(next, "PENDING");
        restart();
        awaitStatus(task, "UNKNOWN");
        String confirmation = attachAttempt(task, """
                {"decision":"CONFIRM","reason":"确认保存","result":"已保存"}
                """);
        api(taskPath(task) + "/resolve", "manager", null, confirmation, 200);
        awaitStatus(task, "SUCCEEDED");
        awaitStatus(next, "SUCCEEDED");
        assertEquals(1, sandbox.calls.size());
        assertEquals("CONFIRM", listSteps(task).get(1).path("decision").stringValue());
    }

    @Test
    @Tag("sandbox")
    @DisplayName("写入回执已提交而步骤中断时，恢复补齐步骤并保持一次写入")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void sandboxUsesCommittedReceipt() throws Exception {
        JsonNode task = interruptTools("UPDATE", 2);
        restart();
        awaitStatus(task, "SUCCEEDED");
        assertEquals(5, listSteps(task).size());
        assertEquals(1L, sandbox.calls.stream().filter(call -> call.endsWith("/WRITE")).count());
        assertEquals(1, writes.get());
    }

    @Test
    @Tag("sandbox")
    @DisplayName("保存后模型失败仍保留文件，保存前绑定变化时拒绝旧实例结果")
    void sandboxRejectsLateWrite() throws Exception {
        planFile("已保存");
        followingReply = "{\"choices\":[]}";
        run(sessionId, "模型异常", null, 502);
        Path target = planPath(sessionId);
        assertEquals("已保存", Files.readString(target));
        String id = instance(sessionId);
        String replacement = UUID.randomUUID().toString();
        sandbox.beforePublish = () -> currentJdbc().update(
                "UPDATE agent_session_sandbox SET sandbox_id=? WHERE session_id=?", replacement, sessionId);
        planFile("来自旧连接");
        JsonNode lost = run(sessionId, "迟到", null, 202);
        assertEquals("UNKNOWN", lost.path("status").stringValue());
        assertEquals("已保存", Files.readString(target));
        sandbox.beforePublish = null;
        currentJdbc().update("UPDATE agent_session_sandbox SET sandbox_id=? WHERE session_id=?", id, sessionId);
        terminate(lost);
        planFile(null);
        run(sessionId, "重新读取", null, 200);
        assertTrue(lastInput.toString().contains("已保存"));
        assertFalse(lastInput.toString().contains("来自旧连接"));
    }

    private void terminate(JsonNode task) throws Exception {
        String decision = attachAttempt(task, """
                {"decision":"TERMINATE","reason":"核实后终止"}
                """);
        api(taskPath(task) + "/resolve", "manager", null, decision, 200);
        awaitStatus(task, "FAILED");
    }

    @Test
    @Tag("sandbox")
    @DisplayName("容器返回中断不保存草稿，人工重试沿用操作号，过期决定无效，终止才放行")
    void sandboxRetriesOnlyWithEvidence() throws Exception {
        planFile("未发布");
        sandbox.loseWrite = true;
        JsonNode lost = run(sessionId, "保存前中断", null, 202);
        assertEquals("UNKNOWN", lost.path("status").stringValue());
        assertFalse(Files.exists(planPath(sessionId)));
        String path = taskPath(lost) + "/resolve";
        JsonNode next = api("tasks", "caller", "next", requestBody(sessionId, "继续"), 202);
        String retry = attachAttempt(lost, """
                {"decision":"RETRY","reason":"核实未保存","notExecuted":true,"executionStopped":true,"safeToRetry":true}
                """);
        for (String key : List.of("notExecuted", "executionStopped", "safeToRetry")) {
            ObjectNode unsafe = (ObjectNode) mapper.readTree(retry);
            api(path, "manager", null, unsafe.put(key, false).toString(), 400);
        }
        api(path, "manager", null, retry, 200);
        awaitStatus(lost, "UNKNOWN");
        JsonNode steps = listSteps(lost);
        assertEquals(steps.get(1).get("operationId"), steps.get(2).get("operationId"));
        assertEquals(2, steps.get(2).get("attemptNo").intValue());
        api(path, "manager", null, retry, 409);
        awaitStatus(next, "PENDING");
        terminate(lost);
        awaitStatus(next, "SUCCEEDED");
        assertFalse(Files.exists(planPath(sessionId)));
        assertEquals(2, sandbox.calls.size());
    }

    @Test
    @Tag("sandbox")
    @DisplayName("按 UTF-8 精确限制 64 KiB，链接和非法参数均在传往容器前拒绝")
    void sandboxLimitsFilesAndPaths() throws Exception {
        contextTokens = 200000;
        restart();
        String text = "读".repeat(21845) + "!";
        assertEquals(65536, text.getBytes(StandardCharsets.UTF_8).length);
        planFile(text);
        run(sessionId, "写边界", null, 200);
        Path file = planPath(sessionId);
        assertEquals(text, Files.readString(file));
        planFile(null);
        run(sessionId, "读边界", null, 200);
        assertTrue(lastInput.toString().contains(text));
        Files.write(file.resolveSibling("binary"), new byte[]{(byte) 0xff});
        Files.writeString(file.resolveSibling("sensitive"), "old-shared");
        Path link = file.resolveSibling("alias");
        Path outside = Files.createDirectory(workspace.resolve("outside"));
        Files.writeString(outside.resolve("note"), "不可见");
        linkDirectory(link, outside);
        try {
            ObjectNode response = mapper.createObjectNode();
            ArrayNode calls = response.putArray("choices").addObject().putObject("message")
                    .put("role", "assistant").putArray("tool_calls");
            for (ObjectNode args : List.of(mapper.createObjectNode(), mapper.createObjectNode().put("path", 7),
                    mapper.createObjectNode().put("path", "/absolute"),
                    mapper.createObjectNode().put("path", "../escape"),
                    mapper.createObjectNode().put("path", "binary"),
                    mapper.createObjectNode().put("path", "sensitive"),
                    mapper.createObjectNode().put("path", "alias/note"),
                    mapper.createObjectNode().put("path", "plan.md").put("sandboxId", "foreign"),
                    mapper.createObjectNode().put("path", "plan.md").put("content", text + "!"))) {
                String name = args.has("content") ? "write_file" : "read_file";
                calls.addObject().put("id", "invalid" + calls.size()).put("type", "function").putObject("function")
                        .put("name", name).put("arguments", args.toString());
            }
            pendingCalls = response.toString();
            run(sessionId, "拒绝非法操作", null, 200);
            int rejected = 0;
            for (JsonNode message : lastInput.path("messages")) {
                if ("tool".equals(message.path("role").stringValue())) {
                    assertTrue(message.path("content").stringValue().contains("工具执行失败"));
                    rejected++;
                }
            }
            assertEquals(9, rejected);
            assertEquals(2, sandbox.calls.size());
            assertEquals(text, Files.readString(file));
            assertFalse(lastInput.toString().contains("不可见"));
            assertFalse(lastInput.toString().contains("old-shared"));
        } finally {
            Files.deleteIfExists(link);
        }
    }

    /** Windows 普通账号无需创建符号链接的特权即可建立目录联接。只操作本次临时目录。 */
    private void linkDirectory(Path link, Path outside) throws Exception {
        if (!System.getProperty("os.name").startsWith("Windows")) {
            Files.createSymbolicLink(link, outside);
            return;
        }
        ProcessBuilder builder = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                "-Command", "New-Item -ItemType Junction -Path $env:TEST_LINK -Target $env:TEST_DIR -ErrorAction Stop");
        builder.environment().put("TEST_LINK", link.toString());
        builder.environment().put("TEST_DIR", outside.toString());
        assertEquals(0, builder.start().waitFor());
        assertEquals(outside.toRealPath(), link.toRealPath());
    }

    @Test
    @Tag("sandbox")
    @DisplayName("同步超时、运行或等待重试时仍续期，回收前的新任务复用原实例")
    void sandboxRenewsWhileQueued() throws Exception {
        waitMillis = 300;
        retryMillis = 4500;
        idle = "1s";
        interval = "500ms";
        ttl = "60s";
        restart();
        pauseMessage = "耗时请求";
        JsonNode task = run(sessionId, pauseMessage, null, 202);
        assertTrue(paused.await(realSandbox ? 30 : 5, TimeUnit.SECONDS));
        String id = instance(sessionId);
        int running = sandbox.renewals.get();
        awaitCondition(() -> sandbox.renewals.get() >= running + 3);
        awaitStatus(task, "RUNNING");
        failures.add(429);
        release.countDown();
        awaitStatus(task, "PENDING");
        int waiting = sandbox.renewals.get();
        awaitCondition(() -> sandbox.renewals.get() >= waiting + 3);
        awaitStatus(task, "PENDING");
        awaitStatus(task, "SUCCEEDED");
        JsonNode follow = api("tasks", "caller", "again", requestBody(sessionId, "下一项"), 202);
        awaitStatus(follow, "SUCCEEDED");
        assertEquals(id, instance(sessionId));
        assertEquals(1, sandbox.creations.get());
        assertEquals(3, requests.get());
    }

    @Test
    @Tag("sandbox")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_SANDBOX", matches = "true")
    @DisplayName("队列清空前补足空闲租期，长期停机后实例到期也不解除待核实的写入")
    void sandboxExpiresDuringDowntime() throws Exception {
        idle = "10s";
        interval = "4s";
        ttl = "60s";
        restart();
        String blocked = sessionId + "B";
        sandbox.loseWrite = true;
        planFile("未核实");
        JsonNode lost = run(blocked, "丢失响应", null, 202);
        awaitStatus(lost, "UNKNOWN");
        String oldId = instance(blocked);
        int before = sandbox.renewals.get();
        awaitCondition(() -> sandbox.renewals.get() > before);
        sandbox.loseWrite = false;
        pauseMessage = "即将清空";
        JsonNode task = api("tasks", "caller", "finish", requestBody(sessionId, pauseMessage), 202);
        assertTrue(paused.await(30, TimeUnit.SECONDS));
        String id = instance(sessionId);
        URI url = URI.create(System.getenv("AGENT_SANDBOX_URL"));
        ConnectionConfig config = ConnectionConfig.builder().domain(url.getAuthority()).protocol(url.getScheme())
                .apiKey(System.getenv("AGENT_SANDBOX_KEY")).disableMetrics(true).build();
        try (SandboxManager manager = SandboxManager.builder().connectionConfig(config).build()) {
            OffsetDateTime shortened = manager.renewSandbox(id, Duration.ofSeconds(5)).getExpiresAt();
            assertTrue(shortened.isBefore(OffsetDateTime.now().plusSeconds(10)));
            release.countDown();
            awaitStatus(task, "SUCCEEDED");
            assertTrue(manager.getSandboxInfo(id).getExpiresAt().isAfter(OffsetDateTime.now().plusSeconds(10)));
            application.close();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
            while (System.nanoTime() < deadline && (!missing(manager, id) || !missing(manager, oldId))) {
                TimeUnit.SECONDS.sleep(1);
            }
            assertTrue(missing(manager, id));
            assertTrue(missing(manager, oldId));
        }
        restart();
        awaitStatus(lost, "UNKNOWN");
        assertEquals(1, sandbox.calls.size());
        JsonNode follow = api("tasks", "caller", "follow", requestBody(blocked, "下一项"), 202);
        awaitStatus(follow, "PENDING");
        terminate(lost);
        awaitStatus(follow, "SUCCEEDED");
        assertNotEquals(oldId, instance(blocked));
        assertEquals(1, sandbox.calls.size());
        assertFalse(Files.exists(planPath(blocked)));
    }

    /** 只有管理面已确认的 404 能证明服务端回收，其他失败不能当作过期。 */
    private boolean missing(SandboxManager manager, String id) {
        try {
            manager.getSandboxInfo(id);
            return false;
        } catch (SandboxNotFoundException missing) {
            return true;
        }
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
                handleMcp(exchange, request);
                return;
            }
            requests.incrementAndGet();
            lastInput = request;
            pauseIfRequested(request);
            inputs.add(request);
            if (toolRounds > 0) {
                toolRounds--;
                sendJson(exchange, """
                        {"choices":[{"message":{"role":"assistant","tool_calls":[
                        {"id":"a","type":"function","function":{"name":"read_file","arguments":"{}"}}
                        ]}}],"usage":{"prompt_tokens":10,"completion_tokens":3}}
                        """);
                return;
            }
            Integer failure = failures.poll();
            if (failure != null) {
                exchange.sendResponseHeaders(failure, -1);
                return;
            }
            String reply = pendingCalls;
            pendingCalls = followingReply;
            followingReply = null;
            if (reply == null) {
                reply = """
                        {"choices":[{"message":{"role":"assistant","content":"收到"}}]}
                        """;
            }
            sendJson(exchange, reply);
        }
    }

    /** 仅挂起匹配的最后一条消息，其他会话仍可继续调用模型。 */
    private void pauseIfRequested(JsonNode request) {
        JsonNode messages = request.path("messages");
        if (pauseMessage == null
                || !pauseMessage.equals(messages.get(messages.size() - 1).path("content").stringValue(""))) {
            return;
        }
        paused.countDown();
        try {
            release.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    /** 将 request 转换为协议响应，使用 exchange 返回会话编号和调用结果。 */
    private void handleMcp(HttpExchange exchange, JsonNode request) throws IOException {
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
                addDiscoveredTools(request, result);
                break;
            case "tools/call":
                handleToolCall(exchange, request, response, result);
                return;
            default:
                exchange.sendResponseHeaders(400, -1);
                return;
        }
        sendJson(exchange, response.toString());
    }

    /** 在重连前后交换冲突名称的顺序，模拟原工具移除、参数变化和错误分页响应。 */
    private void addDiscoveredTools(JsonNode request, ObjectNode result) {
        ArrayNode discovered = result.putArray("tools");
        if (collidingNames && released > 0) {
            discovered.addObject().put("name", "note_read")
                    .putObject("inputSchema").put("type", "object");
        }
        if (!removeOriginal || released == 0) {
            discovered.addObject().put("name", "note.read")
                    .putObject("inputSchema").put("type", changeSchema && released > 0 ? "array" : "object");
        }
        if (collidingNames && released == 0) {
            discovered.addObject().put("name", "note_read").putObject("inputSchema").put("type", "object");
        }
        if (invalidCursor) {
            result.put("nextCursor", 2);
        }
        if (duplicateRemotePage && !request.path("params").has("cursor")) {
            result.put("nextCursor", "second");
        }
    }

    /** 分别模拟写入前断开和写入后丢失响应，只有真正执行的操作才计入写入次数。 */
    private void handleToolCall(HttpExchange exchange, JsonNode request, ObjectNode response,
                                ObjectNode result) throws IOException {
        remoteName = request.path("params").path("name").stringValue();
        remoteArguments = request.path("params").path("arguments").toString();
        if (remoteFailure == 404) {
            remoteFailure = 0;
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        if (remoteFailure == -32602) {
            response.remove("result");
            response.putObject("error").put("code", remoteFailure).put("message", "invalid params");
            sendJson(exchange, response.toString());
            return;
        }
        if (dropBeforeWrite) {
            return;
        }
        writes.incrementAndGet();
        if (loseRemoteReply) {
            return;
        }
        result.putArray("content").addObject().put("type", "text").put("text", "远程笔记");
        sendJson(exchange, response.toString());
    }

    /** 把 reply 作为 JSON 发送给 exchange 对应的本机客户端。 */
    private void sendJson(HttpExchange exchange, String reply) throws IOException {
        byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** 读取 task 的公开步骤。 */
    private JsonNode listSteps(JsonNode task) throws Exception {
        return api(taskPath(task) + "/steps", "caller", null, null, 200).get("steps");
    }

    @Test
    @DisplayName("末轮重试保持原始输入，不再提供工具或重复计费")
    void retriesTheLastRoundWithoutToolsOrDoubleBilling() throws Exception {
        toolRounds = 7;
        failures.add(408);
        failures.add(408);
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","content":"完成"}}],
                 "usage":{"prompt_tokens":14,"completion_tokens":4}}
                """;
        JsonNode task = api("tasks", "caller", "last", requestBody(sessionId, "重试"), 202);
        JsonNode result = awaitStatus(task, "SUCCEEDED");
        assertEquals(84, result.get("inputTokens").longValue());
        assertEquals(25, result.get("outputTokens").longValue());
        assertFalse(result.get("estimated").booleanValue());
        assertTrue(result.get("unconfirmedCost").booleanValue());
        assertEquals(10, inputs.size());
        assertFalse(inputs.get(7).has("tools"));
        assertEquals(inputs.get(7), inputs.get(8));
        assertEquals(inputs.get(8), inputs.get(9));
        JsonNode steps = listSteps(task);
        assertEquals(17, steps.size());
        List<JsonNode> replay = readEvents(subscribe(task, "caller", null, 200), 0);
        assertEquals(37, replay.size());
        for (int index = 0; index < replay.size(); index++) {
            assertEquals(index + 1, replay.get(index).get("eventId").intValue());
        }
        assertEquals(replay.subList(31, 37), readEvents(subscribe(task, "caller", "31", 200), 0));
        // 前两次请求没有已知用量，第三次才收到本轮回答。
        for (int i = 0; i < 3; i++) {
            JsonNode step = steps.get(14 + i);
            assertEquals(8, step.get("roundNo").intValue());
            assertEquals(15, step.get("stepNo").intValue());
            assertEquals(i + 1, step.get("attemptNo").intValue());
            assertEquals(i < 2, step.get("inputTokens").isNull());
            assertEquals(i < 2, step.get("unconfirmedCost").booleanValue());
        }
    }

    @Test
    @DisplayName("暂时故障重试到上限，认证失败不重试，重试中不可取消")
    void exhaustsTransientFailuresButNeverRetriesAuthentication() throws Exception {
        failures.addAll(List.of(429, 503, 502, 500, 401));
        JsonNode task = api("tasks", "caller", "one", requestBody(sessionId, "暂时失败"), 202);
        JsonNode next = api("tasks", "caller", "two", requestBody(sessionId, "永久失败"), 202);
        String path = taskPath(task);
        long deadline = System.nanoTime() + 5_000_000_000L;
        // 等到首次失败已提交且尚未开始重试。
        while (System.nanoTime() < deadline) {
            JsonNode current = api(path, "caller", null, null, 200);
            if (current.has("nextRetryAt")) {
                break;
            }
            TimeUnit.MILLISECONDS.sleep(15);
        }
        assertTrue(awaitStatus(task, "PENDING").has("nextRetryAt"));
        api(path + "/cancel", "caller", null, "{}", 409);
        awaitStatus(next, "PENDING");
        awaitStatus(task, "FAILED");
        awaitStatus(next, "FAILED");
        assertEquals(4, listSteps(task).size());
        assertEquals(1, listSteps(next).size());
    }

    /** 模拟远端已写入但连接中断，同轮第二项操作绝不能启动。 */
    private JsonNode loseWrite() throws Exception {
        loseRemoteReply = true;
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"x","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}},
                {"id":"y","type":"function","function":{"name":"read_file","arguments":"{}"}}
                ]}}]}
                """;
        JsonNode task = api("run", "caller", "write", requestBody(sessionId, "写入"), 202);
        assertEquals("UNKNOWN", task.path("status").stringValue());
        assertEquals(dropBeforeWrite ? 0 : 1, writes.get());
        assertEquals(1, requests.get());
        assertEquals(2, listSteps(task).size());
        return task;
    }

    @Test
    @DisplayName("未配置核实凭据仍可找回待核实任务并在另一会话执行")
    void workbenchWithoutResolution() throws Exception {
        adminKey = "";
        restart();
        JsonNode unknown = loseWrite();
        JsonNode capabilities = api("workbench", "caller", null, null, 200).get("data");
        assertFalse(capabilities.get("resolutionEnabled").booleanValue());
        assertTrue(capabilities.get("manageModels").booleanValue());
        JsonNode current = api("workbench/sessions/" + sessionId, "caller", null, null, 200);
        assertEquals("UNKNOWN", current.at("/data/messages/0/task/status").stringValue());
        assertTrue(current.at("/data/messages/0/risky").booleanValue());
        api(taskPath(unknown) + "/resolve", "caller", null, "{}", 401);
        api(taskPath(unknown) + "/resolve", "manager", null, "{}", 401);
        run(sessionId + "B", "另一会话仍可用", null, 200);
    }

    @Test
    @DisplayName("写入结果不明只阻塞当前会话")
    void blocksOnlyTheSessionWithAnUnknownWrite() throws Exception {
        JsonNode task = loseWrite();
        JsonNode next = api("tasks", "caller", "next", requestBody(sessionId, "后续"), 202);
        run(sessionId + "B", "其他会话", null, 200);
        awaitStatus(next, "PENDING");
        awaitStatus(task, "UNKNOWN");
        assertEquals(1, writes.get());
        assertEquals("UNKNOWN", listSteps(task).get(1).get("status").stringValue());
    }

    /** 在第一轮请求超时后重新发现同名工具，模型仍使用原来的目录。 */
    private JsonNode reconnect() throws Exception {
        failures.add(408);
        collidingNames = true;
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"original","type":"function","function":{"name":"mcp_note_read","arguments":"{\\"n\\":3}"}}
                ]}}]}
                """;
        return api("tasks", "caller", "alias", requestBody(sessionId, "读取"), 202);
    }

    @Test
    @DisplayName("重连后工具别名互换仍按原名和原参数调用")
    void rebindsTheOriginalRemoteTool() throws Exception {
        awaitStatus(reconnect(), "SUCCEEDED");
        assertEquals("note.read", remoteName);
        assertEquals("{\"n\":3}", remoteArguments);
        assertEquals(2, released);
        assertTrue(lastInput.toString().contains("original"));
    }

    @Test
    @DisplayName("原工具消失时不调用占用旧别名的工具")
    void rejectsMissingRemoteTool() throws Exception {
        removeOriginal = true;
        awaitStatus(reconnect(), "FAILED");
        assertEquals(0, writes.get());
        assertEquals(2, released);
    }

    @Test
    @DisplayName("重连后工具参数定义变化时停止调用")
    void rejectsIncompatibleRemoteSchema() throws Exception {
        changeSchema = true;
        awaitStatus(reconnect(), "FAILED");
        assertEquals(0, writes.get());
    }

    /** 开启调度，沿用本次的数据库和工作区重新启动应用。 */
    private void restart() {
        application.close();
        scheduling = true;
        startApplication();
    }

    /** 使用 action 和 step 指定触发故障的步骤及其写入时机，停机后保留已提交的现场。 */
    private JsonNode interruptTools(String action, int step) throws Exception {
        JdbcTemplate jdbc = currentJdbc();
        Path skill = Files.createDirectories(workspace.resolve("skills/review")).resolve("SKILL.md");
        Files.writeString(skill, "原始技能");
        String trigger = "stop_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE " + action + " ON agent_task_step FOR EACH ROW "
                + "BEGIN IF NEW.step_no=" + step
                + " AND (SELECT session_id FROM agent_task WHERE task_id=NEW.task_id)='"
                + sessionId + "' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        collidingNames = true;
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"write_file",\
                "arguments":"{\\"path\\":\\"n.txt\\",\\"content\\":\\"笔记\\"}"}},
                {"id":"b","type":"function","function":{"name":"read_file","arguments":"{\\"path\\":\\"n.txt\\"}"}},
                {"id":"c","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}
                ]}}],"usage":{"prompt_tokens":91,"completion_tokens":9}}
                """;
        JsonNode task;
        try {
            String body = requestBody(sessionId, "整理").replace("}", ",\"skill\":\"review\"}");
            task = api("tasks", "caller", "multi", body, 202);
            awaitStatus(task, "RUNNING");
            stopScheduling();
        } finally {
            currentJdbc().execute("DROP TRIGGER " + trigger);
        }
        Files.writeString(skill, "已修改");
        assertEquals(1, requests.get());
        return task;
    }

    @Test
    @Tag("sandbox")
    @DisplayName("重启仅续跑第三项工具并沿用原技能和已有结果")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void resumesThirdToolAfterRestart() throws Exception {
        JsonNode task = interruptTools("INSERT", 4);
        assertEquals(3, listSteps(task).size());
        assertEquals(0, writes.get());
        restart();
        awaitStatus(task, "SUCCEEDED");
        assertEquals(5, listSteps(task).size());
        assertEquals(1, writes.get());
        assertEquals("note.read", remoteName);
        assertEquals(2, requests.get());
        assertTrue(lastInput.toString().contains("原始技能"));
        assertFalse(lastInput.toString().contains("已修改"));
        assertEquals("笔记", lastInput.get("messages").get(4).get("content").stringValue());
        assertEquals("c", lastInput.get("messages").get(5).get("tool_call_id").stringValue());
    }

    @Test
    @DisplayName("只读工具中断时沿用操作编号重试，不重复写入")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void retriesInterruptedReadOnlyTool() throws Exception {
        JsonNode task = interruptTools("UPDATE", 3);
        restart();
        awaitStatus(task, "SUCCEEDED");
        JsonNode steps = listSteps(task);
        assertEquals(6, steps.size());
        assertEquals(steps.get(2).get("operationId"), steps.get(3).get("operationId"));
        assertEquals(2, steps.get(3).get("attemptNo").intValue());
        assertEquals(1, writes.get());
    }

    @Test
    @DisplayName("恢复时远端服务地址改变则拒绝发送原参数")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void rejectsChangedRemoteService() throws Exception {
        JsonNode task = interruptTools("INSERT", 4);
        mcpPath = "/mcp?different";
        restart();
        awaitStatus(task, "FAILED");
        assertEquals(0, writes.get());
    }

    @Test
    @DisplayName("远端写入后登记失败时重启仍待核实，不重放")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void recoversLostWriteAsUnknown() throws Exception {
        JsonNode task = interruptTools("UPDATE", 4);
        restart();
        awaitStatus(task, "UNKNOWN");
        restart();
        awaitStatus(task, "UNKNOWN");
        assertEquals(1, writes.get());
        assertEquals(1, requests.get());
    }

    @Test
    @DisplayName("管理员补录结果后沿用原调用编号且不重放写入")
    void resolvesAnUnknownWriteWithoutReplayingIt() throws Exception {
        JsonNode task = loseWrite();
        String path = taskPath(task) + "/resolve";
        String confirmation = """
                {"decision":"CONFIRM","reason":"远端确认已完成","result":"已核对"}
                """;
        confirmation = attachAttempt(task, confirmation);
        api(path, "caller", null, confirmation, 401);
        api(path, null, null, confirmation, 401);
        api(path, "invalid", null, confirmation, 401);
        api("tasks/missing/resolve", "manager", null, confirmation, 404);
        awaitStatus(task, "UNKNOWN");
        restart();
        awaitStatus(task, "UNKNOWN");
        assertEquals("PENDING", api(path, "manager", null, confirmation, 200).get("status").stringValue());
        awaitStatus(task, "SUCCEEDED");
        api(path, "manager", null, confirmation, 409);
        assertEquals(1, writes.get());
        JsonNode messages = lastInput.get("messages");
        assertEquals("已核对", messages.get(3).get("content").stringValue());
        assertEquals("x", messages.get(3).get("tool_call_id").stringValue());
        JsonNode attempt = listSteps(task).get(1);
        assertEquals("CONFIRM", attempt.get("decision").stringValue());
        assertTrue(attempt.hasNonNull("resolvedAt"));
    }

    @Test
    @DisplayName("仅确认原操作未执行且已停止后允许安全重试")
    void allowsOnlyConfirmedSafeRetry() throws Exception {
        dropBeforeWrite = true;
        JsonNode task = loseWrite();
        String path = taskPath(task) + "/resolve";
        String retry = """
                {"decision":"RETRY","reason":"已核对原执行","notExecuted":true,"executionStopped":true,"safeToRetry":true}
                """;
        retry = attachAttempt(task, retry);
        api(path, "manager", null, retry.replace("true", "false"), 400);
        awaitStatus(task, "UNKNOWN");
        dropBeforeWrite = false;
        loseRemoteReply = false;
        api(path, "manager", null, retry, 200);
        awaitStatus(task, "SUCCEEDED");
        JsonNode steps = listSteps(task);
        assertEquals("RETRY", steps.get(1).get("decision").stringValue());
        assertEquals(steps.get(1).get("operationId"), steps.get(2).get("operationId"));
        assertEquals(2, steps.get(2).get("attemptNo").intValue());
        assertEquals(1, writes.get());
    }

    /** 针对指定 path 并发提交管理员的核实结论 body。 */
    private CompletableFuture<HttpResponse<String>> submitDecision(String path, String body) {
        HttpRequest request = buildRequest(path, "manager", null, body);
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("并发提交相反核实决定时只有一个生效")
    void commitsOneResolution() throws Exception {
        JsonNode task = loseWrite();
        String path = taskPath(task) + "/resolve";
        String positive = attachAttempt(task, """
                {"decision":"CONFIRM","reason":"已核对","result":"完成"}
                """);
        String negative = attachAttempt(task, """
                {"decision":"TERMINATE","reason":"停止"}
                """);
        CompletableFuture<HttpResponse<String>> confirm = submitDecision(path, positive);
        CompletableFuture<HttpResponse<String>> terminate = submitDecision(path, negative);
        boolean confirmed = confirm.get().statusCode() == 200;
        assertEquals(confirmed ? 409 : 200, terminate.get().statusCode());
        assertEquals(confirmed ? 200 : 409, confirm.get().statusCode());
        awaitStatus(task, confirmed ? "SUCCEEDED" : "FAILED");
        assertEquals(confirmed ? "CONFIRM" : "TERMINATE", listSteps(task).get(1).get("decision").stringValue());
        assertEquals(1, writes.get());
    }

    @Test
    @DisplayName("交接失败时核实决定回滚，终止成功后放行队列")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void rollsBackDecisionAndReleasesTerminatedHead() throws Exception {
        JsonNode task = loseWrite();
        JsonNode next = api("tasks", "caller", "next", requestBody(sessionId, "继续"), 202);
        String path = taskPath(task) + "/resolve";
        String terminate = """
                {"decision":"TERMINATE","reason":"主动终止"}
                """;
        JdbcTemplate jdbc = currentJdbc();
        terminate = attachAttempt(task, terminate);
        String trigger = "resolve_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_queue FOR EACH ROW "
                + "BEGIN IF OLD.session_id='" + sessionId
                + "' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        try {
            api(path, "manager", null, terminate, 500);
            awaitStatus(task, "UNKNOWN");
            awaitStatus(next, "PENDING");
            assertTrue(listSteps(task).get(1).get("decision").isNull());
        } finally {
            jdbc.execute("DROP TRIGGER " + trigger);
        }
        api(path, "manager", null, terminate, 200);
        awaitStatus(task, "FAILED");
        awaitStatus(next, "SUCCEEDED");
        assertEquals(1, writes.get());
    }

    @Test
    @DisplayName("启动时创建原六张表及会话沙箱绑定，保持任务、问答和尝试唯一键")
    void createsTaskTablesAndUniqueKeys() {
        JdbcTemplate jdbc = currentJdbc();
        assertEquals(7, jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name IN ('agent_session','agent_turn','agent_task','agent_task_step',\
                'agent_session_queue','agent_session_owner','agent_session_sandbox')
                """, Integer.class));
        List<String> keys = jdbc.queryForList("""
                SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name IN ('agent_task','agent_task_step') AND non_unique=0
                GROUP BY table_name,index_name
                """, String.class);
        assertTrue(keys.containsAll(List.of("session_id,idempotency_key", "session_id,sequence_no",
                "turn_id", "task_id,step_no,attempt_no")), keys.toString());
    }

    @Test
    @DisplayName("旧问答不可自动认领，新任务只关联本次受理的问答")
    void protectsUnassignedHistoryAndLinksOnlyTheNewTurn() throws Exception {
        JdbcTemplate jdbc = currentJdbc();
        jdbc.update("INSERT INTO agent_session VALUES(?,?,?,0)", sessionId, "", "旧记忆");
        jdbc.update("""
                INSERT INTO agent_turn(session_id,trace_id,question,answer,steps,input_tokens,output_tokens,estimated)
                VALUES(?,UUID(),'原问题','原回答','',3,4,FALSE)
                """, sessionId);
        run(sessionId, "新问题", null, 404);
        api("tasks", "visitor", "old", requestBody(sessionId, "认领历史"), 404);
        assertEquals(0, requests.get());
        jdbc.update("INSERT INTO agent_session_owner(session_id,owner_id) VALUES(?,'alice')", sessionId);
        api("run", "visitor", null, requestBody(sessionId, "读取历史"), 404);
        JsonNode current = run(sessionId, "新问题", null, 200);
        assertTrue(lastInput.toString().contains("旧记忆"));
        assertTrue(lastInput.toString().contains("原回答"));
        restart();
        awaitStatus(current, "SUCCEEDED");
        assertEquals(1, requests.get());
        jdbc = currentJdbc();
        assertEquals(2, countTurns(jdbc));
        assertEquals(current.get("traceId").stringValue(), jdbc.queryForObject("""
                SELECT agent_turn.trace_id FROM agent_turn JOIN agent_task USING(turn_id) WHERE task_id=?
                """, String.class, current.get("taskId").stringValue()));
        assertEquals("新问题", jdbc.queryForObject("""
                SELECT question FROM agent_turn JOIN agent_task USING(turn_id) WHERE task_id=?
                """, String.class, current.get("taskId").stringValue()));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM agent_turn a LEFT JOIN agent_task t USING(turn_id)
                WHERE a.session_id=? AND t.task_id IS NULL
                """, Integer.class, sessionId));
    }

    @Test
    @DisplayName("调用前检查点超限时不请求模型或记录尝试")
    void rejectsOversizedCheckpointBeforeCalling() throws Exception {
        checkpointBytes = 128;
        restart();
        JsonNode task = api("tasks", "caller", "bounded", requestBody(sessionId, "限制"), 202);
        awaitStatus(task, "FAILED");
        assertEquals(0, requests.get());
        assertTrue(listSteps(task).isEmpty());
    }

    @Test
    @DisplayName("同步异步入口并发提交同键时只执行一次")
    @Tag("sandbox")
    void concurrentClientsShareOneExecution() throws Exception {
        waitMillis = 500;
        restart();
        pauseMessage = "共同提交";
        String body = requestBody(sessionId, pauseMessage);
        CompletableFuture<HttpResponse<String>> sync = startRequest("run", "cross", body);
        CompletableFuture<HttpResponse<String>> async = startRequest("tasks", "cross", body);
        assertTrue(paused.await(realSandbox ? 30 : 5, TimeUnit.SECONDS));
        api("tasks", "caller", "cross", requestBody(sessionId, "不同"), 409);
        api("run", "caller", "cross", body.replace("}", ",\"skill\":\"review\"}"), 409);
        assertEquals(1, sandbox.creations.get());
        assertEquals(202, async.get().statusCode());
        assertEquals(202, sync.get().statusCode());
        JsonNode task = mapper.readTree(async.get().body());
        JsonNode other = mapper.readTree(sync.get().body());
        assertEquals(task.get("taskId"), other.get("taskId"));
        assertNotEquals(task.get("traceId"), other.get("traceId"));
        assertEquals(1, api("sessions/" + sessionId + "/tasks", "caller", null, null, 200).get("tasks").size());
        release.countDown();
        awaitStatus(task, "SUCCEEDED");
        assertEquals(1, requests.get());
    }

    /** 将处理内容 body 与管理员实际查看的 task 当前步骤及尝试进行绑定。 */
    private String attachAttempt(JsonNode task, String body) throws Exception {
        JsonNode steps = listSteps(task);
        JsonNode current = steps.get(steps.size() - 1);
        ObjectNode request = (ObjectNode) mapper.readTree(body);
        request.set("operationId", current.get("operationId"));
        request.set("attemptNo", current.get("attemptNo"));
        return request.toString();
    }

    @Test
    @DisplayName("再次丢失回复时拒绝上一尝试的核实决定")
    void rejectsStaleResolutionAfterAnotherLostReply() throws Exception {
        dropBeforeWrite = true;
        JsonNode task = loseWrite();
        String path = taskPath(task) + "/resolve";
        String retry = attachAttempt(task, """
                {"decision":"RETRY","reason":"已核对","notExecuted":true,"executionStopped":true,"safeToRetry":true}
                """);
        dropBeforeWrite = false;
        api(path, "manager", null, retry, 200);
        awaitStatus(task, "UNKNOWN");
        api(path, "manager", null, retry, 409);
        assertEquals(1, writes.get());
        assertEquals(2, listSteps(task).get(2).get("attemptNo").intValue());
    }

    @Test
    @DisplayName("拒收回显凭据的回复，仅保留已知用量")
    void rejectsCredentialEchoes() throws Exception {
        JdbcTemplate jdbc = currentJdbc();
        // 逐一验证含上下文的短密钥和未经许可的认证头。
        for (String text : List.of("echo local value", "X-API-Key: leaked", "echo visitor value")) {
            pendingCalls = """
                    {"choices":[{"message":{"role":"assistant","content":"%s"}}],
                     "usage":{"prompt_tokens":23,"completion_tokens":5}}
                    """.formatted(text);
            JsonNode task = api("tasks", "caller", UUID.randomUUID().toString(), requestBody(sessionId, "查询"), 202);
            JsonNode result = awaitStatus(task, "FAILED");
            JsonNode steps = listSteps(task);
            assertEquals(1, steps.size());
            JsonNode attempt = steps.get(0);
            assertEquals("FAILED", attempt.get("status").stringValue());
            assertEquals(23, attempt.get("inputTokens").intValue());
            assertEquals(5, attempt.get("outputTokens").intValue());
            assertFalse(attempt.get("estimated").booleanValue());
            assertFalse(attempt.get("unconfirmedCost").booleanValue());
            assertEquals(23, result.get("inputTokens").intValue());
            assertEquals(5, result.get("outputTokens").intValue());
            assertFalse(result.get("estimated").booleanValue());
            assertFalse(result.get("unconfirmedCost").booleanValue());
            assertFalse(result.toString().contains(text));
            assertFalse(steps.toString().contains(text));
            assertEquals(0, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM agent_task t JOIN agent_task_step s USING(task_id)
                    WHERE task_id=? AND (CAST(t.checkpoint_json AS CHAR) LIKE ? OR CAST(s.result_json AS CHAR) LIKE ?)
                    """, Integer.class, task.get("taskId").stringValue(), "%" + text + "%", "%" + text + "%"));
        }
        assertEquals(0, countTurns(jdbc));
    }

    @Test
    @DisplayName("回复超限仍保留估算和未知费用，已计用量不重复")
    void keepsUsageWhenModelCheckpointIsTooLarge() throws Exception {
        checkpointBytes = 32768;
        restart();
        toolRounds = 1;
        failures.add(408);
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","content":"%s"}}]}
                """.formatted("x".repeat(checkpointBytes));
        JsonNode task = api("tasks", "caller", "large-reply", requestBody(sessionId, "超限"), 202);
        JsonNode result = awaitStatus(task, "FAILED");
        JsonNode steps = listSteps(task);
        assertEquals(4, steps.size());
        assertTrue(steps.get(2).get("unconfirmedCost").booleanValue());
        JsonNode attempt = steps.get(3);
        assertEquals("FAILED", attempt.get("status").stringValue());
        assertTrue(attempt.get("estimated").booleanValue());
        assertFalse(attempt.get("unconfirmedCost").booleanValue());
        assertTrue(result.get("estimated").booleanValue());
        assertTrue(result.get("unconfirmedCost").booleanValue());
        assertEquals(10 + attempt.get("inputTokens").longValue(), result.get("inputTokens").longValue());
        assertEquals(3 + attempt.get("outputTokens").longValue(), result.get("outputTokens").longValue());
        assertFalse(result.has("reply"));
    }

    @Test
    @DisplayName("正文或分页参数绑定失败时仍返回独立追踪编号")
    void keepsTraceForMalformedInput() throws Exception {
        JsonNode malformed = api("tasks", "caller", "a", "{", 400);
        JsonNode invalid = api("sessions/" + sessionId + "/tasks?limit=x", "caller", null, null, 400);
        assertTrue(malformed.hasNonNull("traceId"));
        assertTrue(invalid.hasNonNull("traceId"));
        assertNotEquals(malformed.get("traceId"), invalid.get("traceId"));
    }

    @Test
    @DisplayName("截断回复记录已知用量，损坏回复保留未知费用")
    void keepsUsageForRejectedModelReply() throws Exception {
        pendingCalls = """
                {"choices":[{"finish_reason":"length","message":{"role":"assistant","content":"片段"}}],
                "usage":{"prompt_tokens":23,"completion_tokens":5}}
                """;
        JsonNode first = run(sessionId, "截断", null, 502);
        JsonNode attempt = listSteps(first).get(0);
        assertEquals(23, attempt.get("inputTokens").intValue());
        assertEquals(5, attempt.get("outputTokens").intValue());
        assertFalse(attempt.get("unconfirmedCost").booleanValue());
        pendingCalls = "{";
        JsonNode second = run(sessionId, "损坏", null, 502);
        assertTrue(second.get("unconfirmedCost").booleanValue());
        assertTrue(listSteps(second).get(0).get("unconfirmedCost").booleanValue());
    }

    @Test
    @DisplayName("拒收回复的聚合用量可超过单次 long 上限，详情和历史仍返回精确整数")
    void readsLargeRejectedUsage() throws Exception {
        toolRounds = 1;
        pendingCalls = """
                {"choices":[{"finish_reason":"length","message":{"role":"assistant","content":"截断"}}],
                 "usage":{"prompt_tokens":9223372036854775807,"completion_tokens":1}}
                """;
        JsonNode failed = run(sessionId, "统计各轮用量", null, 502);
        // 第一轮模型收到 10 个输入 Token，第二轮的回复被拒收，但已有用量仍需累加。
        String expected = "9223372036854775817";
        assertEquals(expected, failed.get("inputTokens").toString());
        assertEquals(expected, api(taskPath(failed), "caller", null, null, 200).get("inputTokens").toString());
        JsonNode history = api("sessions/" + sessionId + "/tasks", "caller", null, null, 200);
        assertEquals(expected, history.get("tasks").get(0).get("inputTokens").toString());
        List<JsonNode> events = readEvents(subscribe(failed, "caller", null, 200), 0);
        assertEquals(expected, events.getLast().at("/usage/inputTokens").toString());
    }

    @Test
    @DisplayName("检查点与所属任务错配时拒绝核实，两个会话的操作都保持待核实")
    void refusesMismatchedCheckpoint() throws Exception {
        JsonNode first = loseWrite();
        requestRemoteCall();
        JsonNode second = run(sessionId + "B", "另一项写入", null, 202);
        assertEquals("UNKNOWN", second.get("status").stringValue());
        String decision = attachAttempt(first, """
                {"decision":"TERMINATE","reason":"已核实停止"}
                """);
        // 仅在两个随机测试会话间模拟存量现场错配，不能使用现场中的外部编号更新其他任务。
        currentJdbc().update("""
                UPDATE agent_task SET checkpoint_json = JSON_SET(checkpoint_json, '$.taskId', ?)
                WHERE task_id = ?
                """, second.get("taskId").stringValue(), first.get("taskId").stringValue());

        api(taskPath(first) + "/resolve", "manager", null, decision, 409);

        for (JsonNode pending : List.of(first, second)) {
            assertEquals("UNKNOWN", listSteps(pending).get(1).get("status").stringValue());
            assertEquals("UNKNOWN", api(taskPath(pending), "caller", null, null, 200).get("status").stringValue());
        }
    }

    /** 请求一次远端操作。 */
    private void requestRemoteCall() {
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                  {"id":"r","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}
                ]}}]}
                """;
    }

    @Test
    @DisplayName("MCP 会话失效时不重放有副作用的调用")
    void doesNotReplayAnExpiredMcpCall() throws Exception {
        remoteFailure = 404;
        requestRemoteCall();
        JsonNode task = run(sessionId, "远端写入", null, 202);
        assertEquals("UNKNOWN", task.get("status").stringValue());
        assertEquals(0, writes.get());
    }

    @Test
    @DisplayName("明确的远端参数错误按原编号反馈给模型")
    void pairsExplicitRemoteArgumentError() throws Exception {
        remoteFailure = -32602;
        requestRemoteCall();
        run(sessionId, "远端参数", null, 200);
        JsonNode result = lastInput.get("messages").get(3);
        assertEquals("r", result.get("tool_call_id").stringValue());
        assertTrue(result.get("content").stringValue().contains("失败"));
        assertEquals(0, writes.get());
    }

    @Test
    @DisplayName("调低检查点上限后仍可终止原待核实任务")
    void canTerminateAfterReducingCheckpointLimit() throws Exception {
        JsonNode task = loseWrite();
        checkpointBytes = 128;
        restart();
        String path = taskPath(task) + "/resolve";
        String body = attachAttempt(task, """
                {"decision":"TERMINATE","reason":"停止"}
                """);
        api(path, "manager", null, body, 200);
        awaitStatus(task, "FAILED");
    }

    @Test
    @DisplayName("领取事务持有队首锁时并发取消不能抢先提交")
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void doesNotCancelWhileClaimCommits() throws Exception {
        JdbcTemplate jdbc = currentJdbc();
        String trigger = "claim_" + sessionId.replace("-", "");
        String ready = "ready_" + sessionId;
        String gate = "gate_" + sessionId;
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_task FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND OLD.status='PENDING' AND NEW.status='RUNNING' "
                + "THEN DO GET_LOCK('" + ready + "',0); DO GET_LOCK('" + gate + "',10); "
                + "DO RELEASE_LOCK('" + gate + "'); DO RELEASE_LOCK('" + ready + "'); END IF; END");
        try (Connection connection = application.getBean(DataSource.class).getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("SELECT GET_LOCK('" + gate + "',0)");
            try {
                JsonNode task = api("tasks", "caller", "race", requestBody(sessionId, "启动竞争"), 202);
                long deadline = System.nanoTime() + 5_000_000_000L;
                // 只有调度线程进入领取事务的触发器后，才开始取消请求。
                while (jdbc.queryForObject("SELECT IS_USED_LOCK(?)", Long.class, ready) == null) {
                    assertTrue(System.nanoTime() < deadline);
                    TimeUnit.MILLISECONDS.sleep(10);
                }
                CompletableFuture<HttpResponse<String>> cancel =
                        startRequest(taskPath(task) + "/cancel", "race", "{}");
                assertEquals(0, requests.get());
                assertFalse(cancel.isDone());
                statement.execute("SELECT RELEASE_LOCK('" + gate + "')");
                assertEquals(409, cancel.get().statusCode());
                awaitStatus(task, "SUCCEEDED");
                assertEquals(1, requests.get());
                assertEquals(1, listSteps(task).size());
            } finally {
                statement.execute("SELECT RELEASE_LOCK('" + gate + "')");
            }
        } finally {
            jdbc.execute("DROP TRIGGER " + trigger);
        }
    }
}
