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
    private final java.util.concurrent.CountDownLatch paused = new java.util.concurrent.CountDownLatch(1);
    private final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    private final java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
    private volatile String pauseMessage;
    private boolean scheduling = true;
    private String mcpPath = "/mcp";
    private int checkpointBytes = 4194304;
    private volatile String pendingCalls;
    private final java.util.List<JsonNode> inputs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.Queue<Integer> failures = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private volatile int toolRounds;
    private volatile String followingReply;
    private volatile String remoteName;
    private volatile boolean collidingNames;
    private volatile boolean removeOriginal;
    private volatile boolean changeSchema;
    private volatile String remoteArguments;
    private volatile boolean loseRemoteReply;
    private volatile boolean dropBeforeWrite;
    private final java.util.concurrent.atomic.AtomicInteger writes = new java.util.concurrent.atomic.AtomicInteger();
    private volatile int released;
    private volatile boolean failDiscovery;
    private volatile int remoteFailure;
    private volatile boolean invalidCursor;
    private volatile boolean duplicateRemotePage;

    /** 在本机随机端口提供模型服务并启动示例。 */
    @BeforeEach
    void Start() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstream.createContext("/", this);
        upstream.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        upstream.start();
        StartApplication();
    }

    /** 启动新实例，沿用本次测试的专用数据库和工作区。 */
    private void StartApplication() {
        String base = "http://127.0.0.1:" + upstream.getAddress().getPort();
        application = SpringApplication.run(MiniAgentHarnessApplication.class,
                "--agent.retry-delay-ms=200", "--agent.wait-ms=900", "--agent.scheduling=" + scheduling, "--agent.scan-ms=50",
                "--server.port=0", "--agent.api-key=old-shared", "--agent.admin-key=manager",
                "--agent.callers=alice=caller,bob=visitor,third=third\"secret",
                "--spring.datasource.url=" + System.getenv("AGENT_TEST_DB_URL"),
                "--agent.checkpoint-bytes=" + checkpointBytes,
                "--agent.workspace=" + workspace, "--agent.model.url=" + base + "/chat",
                "--agent.model.name=local", "--agent.model.api-key=local", "--agent.mcp-url=" + base + mcpPath);
        int port = ((WebServerApplicationContext) application).getWebServer().getPort();
        endpoint = URI.create("http://127.0.0.1:" + port + "/agent/run");
    }

    /** 每个用例结束后释放 HTTP 服务和数据库连接池。 */
    @AfterEach
    void Stop() {
        release.countDown();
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
        HttpRequest request = HttpRequest.newBuilder(endpoint).header("X-API-Key", "caller").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        JsonNode result = mapper.readTree(response.body());
        assertFalse(result.path("traceId").stringValue("").isBlank());
        return result;
    }

    /** 模型在 JSON 参数中回显含引号的个人凭据时，停止保存和后续调用。 */
    @Test
    void RejectsEscapedCredentialsInsideToolArguments() throws Exception {
        String arguments = mapper.createObjectNode().put("path", "third\"secret").toString();
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"read_file","arguments":%s}}
                ]}}]}
                """.formatted(mapper.writeValueAsString(arguments));
        JsonNode failed = Run(sessionId, "检查回显", null, 400);
        assertEquals("FAILED", failed.path("status").stringValue());
        assertEquals(1, requests.get());
        assertEquals(1, Steps(failed).size());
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

    /** 两页返回同一个原名和参数定义时，拒绝整个目录并释放会话。 */
    @Test
    void RejectsDuplicateRemoteNameAcrossPages() throws Exception {
        duplicateRemotePage = true;
        JsonNode failed = Run(sessionId, "查询工具", null, 502);
        assertEquals("FAILED", failed.path("status").stringValue());
        assertTrue(Steps(failed).isEmpty());
        assertEquals(0, requests.get());
        assertNull(remoteName);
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
        HttpResponse<String> response = client.send(Request(path, key, token, body), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    /** 创建指向 path 的请求，按需设置凭据 key、幂等键 token 和正文 body。 */
    private HttpRequest Request(String path, String key, String token, String body) {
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
    private String Body(String id, String message) {
        return mapper.createObjectNode().put("sessionId", id).put("message", message).toString();
    }

    /** 会话归属先于幂等判重和读取。另一用户即使知道任务和请求的全部标识也不能访问。 */
    @Test
    void EnforcesOwnershipAcrossAllEndpoints() throws Exception {
        StopScheduling();
        String body = Body(sessionId, "仅本人可见");
        Api("tasks", "old-shared", "same", body, 401);
        JsonNode first = Api("tasks", "caller", "same", body, 202);
        String path = "tasks/" + first.path("taskId").stringValue();
        String history = "sessions/" + sessionId + "/tasks";
        Api("tasks", "visitor", "same", body, 404);
        Api("run", "visitor", "same", Body(sessionId, "其他内容"), 404);
        Api("tasks", "visitor", "new", body.replace("}", ",\"ownerId\":\"alice\"}"), 404);
        Api(path, "visitor", null, null, 404);
        Api(path + "/steps", "visitor", null, null, 404);
        Api(path + "/cancel", "visitor", null, "{}", 404);
        Api(path + "/resolve", "caller", null, "{}", 401);
        Api(path + "/resolve", "visitor", null, "{}", 401);
        Api(path, "manager", null, null, 401);
        assertTrue(Api(history, "visitor", null, null, 200).path("tasks").isEmpty());
        assertEquals(1, Api(history, "caller", null, null, 200).path("tasks").size());
        assertEquals("PENDING", Api(path, "caller", null, null, 200).path("status").stringValue());
        assertEquals(first.path("taskId"), Api("tasks", "caller", "same", body, 202).path("taskId"));
        assertEquals(2, Api("tasks", "caller", "new", body, 202).path("sequenceNo").longValue());
        CancelPending(sessionId);
        assertEquals(0, requests.get());
    }

    /** 已受理但归属不明的任务只有在管理员核对后才允许执行。 */
    @Test
    void PausesUnassignedSessionBeforeDispatch() throws Exception {
        StopScheduling();
        String body = Body(sessionId, "旧任务");
        JsonNode pending = Api("tasks", "caller", "old", body, 202);
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        jdbc.update("UPDATE agent_session_owner SET owner_id=NULL WHERE session_id=?", sessionId);
        Restart();
        Api("tasks", "visitor", "old", body, 404);
        Api("tasks/" + pending.path("taskId").stringValue(), "caller", null, null, 404);
        Run(sessionId.toLowerCase(), "可执行", null, 200);
        assertEquals(1, requests.get());
        assertEquals(1, released);
        application.getBean(org.springframework.jdbc.core.JdbcTemplate.class).update(
                "UPDATE agent_session_owner SET owner_id='alice' WHERE session_id=?", sessionId);
        Await(pending, "SUCCEEDED");
        assertEquals(2, requests.get());
    }

    /** 两名调用者同时首次提交时，只有一人能继续读取和撤销该任务。 */
    @Test
    void AssignsANewSessionToOnlyOneCaller() throws Exception {
        StopScheduling();
        String body = Body(sessionId, "同时受理");
        var first = StartRequest("tasks", "key", body);
        var second = client.sendAsync(Request("tasks", "visitor", "key", body), HttpResponse.BodyHandlers.ofString());
        var left = first.get();
        var right = second.get();
        boolean aliceWon = left.statusCode() == 202;
        assertEquals(202, aliceWon ? left.statusCode() : right.statusCode());
        assertEquals(404, aliceWon ? right.statusCode() : left.statusCode());
        String owner = aliceWon ? "caller" : "visitor";
        String other = aliceWon ? "visitor" : "caller";
        JsonNode accepted = mapper.readTree(aliceWon ? left.body() : right.body());
        String path = "tasks/" + accepted.path("taskId").stringValue();
        assertEquals(1, accepted.path("sequenceNo").longValue());
        Api(path, other, null, null, 404);
        Api(path + "/cancel", other, null, "{}", 404);
        assertEquals("CANCELLED", Api(path + "/cancel", owner, null, "{}", 200).path("status").stringValue());
        assertEquals(0, requests.get());
    }

    /** 仅存文件的旧会话不可自动认领。两个合法会话使用同名文件时返回各自的内容和历史。 */
    @Test
    void ScopesFilesAndConversationBeforeRunningTools() throws Exception {
        Path root = workspace;
        workspace = workspace.resolve("missing").resolve("..");
        Restart();
        String legacy = "Old-" + sessionId;
        String directory = java.util.HexFormat.of().formatHex(legacy.getBytes(StandardCharsets.UTF_8));
        Files.writeString(Files.createDirectories(root.resolve("sessions").resolve(directory)).resolve("a.txt"), "旧资料");
        Api("run", "visitor", null, Body(legacy, "读取"), 404);
        assertEquals(0, requests.get());
        String write = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"w","type":"function","function":{"name":"write_file","arguments":"{\\"path\\":\\"a.txt\\",\\"content\\":\\"%s\\"}"}}
                ]}}]}
                """;
        String read = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"r","type":"function","function":{"name":"read_file","arguments":"{\\"path\\":\\"a.txt\\"}"}}
                ]}}]}
                """;
        pendingCalls = write.formatted("甲文件");
        String firstBody = Body(sessionId, "记住：甲记忆");
        JsonNode first = Api("run", "caller", "same", firstBody, 200);
        Api("run", "visitor", "same", firstBody, 404);
        Api("tasks/" + first.path("taskId").stringValue(), "visitor", null, null, 404);
        assertEquals(2, requests.get());
        String other = sessionId.toLowerCase();
        pendingCalls = write.formatted("乙文件");
        Api("run", "visitor", "same", Body(other, "记住：乙记忆"), 200);
        Restart();
        pendingCalls = read;
        Api("run", "visitor", null, Body(other, "读文件"), 200);
        assertTrue(lastInput.toString().contains("乙记忆"));
        assertFalse(lastInput.toString().contains("甲记忆"));
        assertTrue(lastInput.toString().contains("乙文件"));
        pendingCalls = read;
        Run(sessionId, "读文件", null, 200);
        assertTrue(lastInput.toString().contains("甲记忆"));
        assertFalse(lastInput.toString().contains("乙记忆"));
        assertTrue(lastInput.toString().contains("甲文件"));
        assertEquals(8, requests.get());
    }

    /** 只有授权的新请求占用序号。重复请求沿用任务编号，冲突和无凭据请求均不改变队列。 */
    @Test
    void AcceptsOncePerSessionAndKey() throws Exception {
        StopScheduling();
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
        CancelPending(sessionId);
        CancelPending(sessionId.toLowerCase());
    }

    /** 在后台向 path 提交携带同一 token 的请求 body，返回待检查的 HTTP 响应。 */
    private java.util.concurrent.CompletableFuture<HttpResponse<String>> StartRequest(
            String path, String token, String body) {
        HttpRequest request = Request(path, "caller", token, body);
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    /** 并发首次受理时只能创建一个任务，每个 HTTP 请求仍有独立编号。 */
    @Test
    void DeduplicatesConcurrentRequests() throws Exception {
        StopScheduling();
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
        CancelPending(sessionId);
    }

    /** 只在显式授权的测试库中注入事务故障，触发器限定本次随机会话。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void RollsBackSubmissionIfHeadCannotBeUpdated() throws Exception {
        StopScheduling();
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
        CancelPending(sessionId);
    }

    /** 重启时暂不启用调度，便于观察受理状态。 */
    private void StopScheduling() {
        application.close();
        scheduling = false;
        StartApplication();
    }

    /** 按任务 task 轮询直到出现 status，超时报告最后一次观察。 */
    private JsonNode Await(JsonNode task, String status) throws Exception {
        String path = "tasks/" + task.get("taskId").stringValue();
        long deadline = System.nanoTime() + 10_000_000_000L;
        JsonNode current;
        // 通过公开状态观察调度，避免假设数据库或线程的执行速度。
        do {
            current = Api(path, "caller", null, null, 200);
            if (status.equals(current.path("status").stringValue())) {
                return current;
            }
            Thread.sleep(30);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(current.toString());
    }

    /** 队首阻塞时，其他会话可完成。同一会话后续任务等到记忆提交才启动。 */
    @Test
    void SchedulesOnlySessionHeads() throws Exception {
        pauseMessage = "记住：first";
        String body = Body(sessionId, pauseMessage);
        JsonNode first = Api("tasks", "caller", "one", body, 202);
        assertTrue(paused.await(5, java.util.concurrent.TimeUnit.SECONDS));
        JsonNode second = Api("tasks", "caller", "two", Body(sessionId, "second"), 202);
        JsonNode other = Api("tasks", "caller", "one", Body(sessionId + "B", "independent"), 202);
        Await(other, "SUCCEEDED");
        Await(second, "PENDING");
        assertEquals(first.get("taskId"), Api("tasks", "caller", "one", body, 202).get("taskId"));
        assertEquals(2, requests.get());
        release.countDown();
        Await(first, "SUCCEEDED");
        Await(second, "SUCCEEDED");
        assertTrue(lastInput.toString().contains("本会话的长期记忆"));
        assertTrue(lastInput.toString().contains("收到"));
        assertEquals("收到", Api("tasks", "caller", "one", body, 200).path("reply").stringValue());
        assertEquals(3, requests.get());
    }

    /** 拒绝最后一次队首更新，确认已经写入事务的问答和会话也会一起回滚。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void RollsBackFinalSubmission() throws Exception {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        String trigger = "finish_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_queue FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND NEW.head_task_id IS NULL "
                + "AND OLD.head_task_id IS NOT NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        JsonNode task;
        try {
            task = Api("tasks", "caller", "final", Body(sessionId, "记住：rollback"), 202);
            Await(task, "RUNNING");
            application.close();
        } finally {
            scheduling = false;
            StartApplication();
            jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
            jdbc.execute("DROP TRIGGER " + trigger);
        }
        Await(task, "RUNNING");
        assertEquals(1, requests.get());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM agent_turn WHERE session_id=?", Integer.class, sessionId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM agent_session WHERE session_id=?", Integer.class, sessionId));
        assertEquals(task.get("taskId").stringValue(), jdbc.queryForObject(
                "SELECT head_task_id FROM agent_session_queue WHERE session_id=?", String.class, sessionId));
        Restart();
        Await(task, "SUCCEEDED");
        Restart();
        Await(task, "SUCCEEDED");
        assertEquals(1, requests.get());
        jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM agent_turn WHERE session_id=?", Integer.class, sessionId));
    }

    /** 明确失败的任务保留失败记录并放行后续任务，同键重提不再请求模型。 */
    @Test
    void FailedHeadReleasesQueue() throws Exception {
        pendingCalls = "{}";
        String body = Body(sessionId, "失败");
        JsonNode first = Api("tasks", "caller", "fail", body, 202);
        JsonNode next = Api("tasks", "caller", "ok", Body(sessionId, "继续"), 202);
        Await(first, "FAILED");
        Await(next, "SUCCEEDED");
        assertEquals("FAILED", Api("tasks", "caller", "fail", body, 200).path("status").stringValue());
        assertEquals(2, requests.get());
    }

    /** 同步请求超时以后异步查询仍指向同一任务，只发生一次外部请求。 */
    @Test
    void SharesQueueAcrossSubmissionModes() throws Exception {
        pauseMessage = "等待";
        String body = Body(sessionId, pauseMessage);
        Api("run", null, null, body, 401);
        var sync = StartRequest("run", "same", body);
        assertTrue(paused.await(5, java.util.concurrent.TimeUnit.SECONDS));
        JsonNode async = Api("tasks", "caller", "same", body, 202);
        assertEquals(202, sync.get().statusCode());
        JsonNode timeout = mapper.readTree(sync.get().body());
        assertEquals(async.get("taskId"), timeout.get("taskId"));
        assertNotEquals(async.get("traceId"), timeout.get("traceId"));
        assertEquals(async.get("taskId"), Api("tasks", "caller", "same", body, 202).get("taskId"));
        Api("run", "caller", "same", Body(sessionId, "改动"), 409);
        release.countDown();
        Await(async, "SUCCEEDED");
        assertEquals("收到", Api("run", "caller", "same", body, 200).path("reply").stringValue());
        assertEquals(1, requests.get());
        assertEquals(2, Api("run", "caller", null, body, 200).path("sequenceNo").longValue());
        assertEquals(3, Api("run", "caller", null, body, 200).path("sequenceNo").longValue());
    }

    /** 跨多页读取会话任务，重复受理和大小写不同的会话均不影响本会话序号。 */
    @Test
    void PagesHistoryBySequence() throws Exception {
        String path = "sessions/" + sessionId + "/tasks?limit=2";
        Api(path, "bad", null, null, 401);
        assertTrue(Api(path, "caller", null, null, 200).path("tasks").isEmpty());
        String body = Body(sessionId, "历史");
        JsonNode first = Api("tasks", "caller", "a", body, 202);
        JsonNode second = Api("tasks", "caller", "b", body, 202);
        JsonNode third = Api("tasks", "caller", "c", body, 202);
        JsonNode other = Api("tasks", "caller", "a", Body(sessionId.toLowerCase(), "历史"), 202);
        Await(other, "SUCCEEDED");
        Await(third, "SUCCEEDED");
        Api("tasks", "caller", "b", body, 200);
        JsonNode page = Api(path, "caller", null, null, 200).get("tasks");
        assertEquals(2, page.size());
        assertEquals(first.get("taskId"), page.get(0).get("taskId"));
        assertEquals(second.get("taskId"), page.get(1).get("taskId"));
        JsonNode tail = Api(path + "&after=2", "caller", null, null, 200).get("tasks");
        assertEquals(1, tail.size());
        assertEquals(third.get("taskId"), tail.get(0).get("taskId"));
        assertEquals("SUCCEEDED", tail.get(0).get("status").stringValue());
        assertTrue(Api(path + "&after=3", "caller", null, null, 200).get("tasks").isEmpty());
    }

    /** 取消成功后按原键查询终态，启动获胜时拒绝取消。 */
    @Test
    void CancelsOnlyBeforeFirstClaim() throws Exception {
        StopScheduling();
        String body = Body(sessionId, "撤销");
        JsonNode first = Api("tasks", "caller", "first", body, 202);
        JsonNode next = Api("tasks", "caller", "next", body, 202);
        JsonNode tail = Api("tasks", "caller", "tail", body, 202);
        String cancel = "tasks/" + first.get("taskId").stringValue() + "/cancel";
        Api(cancel, null, null, "{}", 401);
        Api("tasks/absent/cancel", "caller", null, "{}", 404);
        Api(cancel, "caller", null, "{}", 200);
        Api(cancel, "caller", null, "{}", 409);
        assertEquals("CANCELLED", Api("run", "caller", "first", body, 200).get("status").stringValue());
        Api("tasks/" + tail.get("taskId").stringValue() + "/cancel", "caller", null, "{}", 200);
        assertEquals(0, requests.get());
        application.close();
        scheduling = true;
        StartApplication();
        Await(next, "SUCCEEDED");
        Api("tasks/" + next.get("taskId").stringValue() + "/cancel", "caller", null, "{}", 409);
        assertEquals(1, requests.get());
        assertEquals(0, writes.get());
        assertTrue(Steps(first).isEmpty());
        assertTrue(Steps(tail).isEmpty());
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM agent_turn WHERE session_id=?", Integer.class, sessionId));
    }

    /** 取消本测试会话 id 遗留的未启动任务，避免下一次启动时访问错误的模拟服务。 */
    private void CancelPending(String id) throws Exception {
        JsonNode page = Api("sessions/" + id + "/tasks", "caller", null, null, 200);
        // 这些任务在关闭调度期间受理，均尚未启动。
        for (JsonNode task : page.get("tasks")) {
            Api("tasks/" + task.get("taskId").stringValue() + "/cancel", "caller", null, "{}", 200);
        }
    }

    /** 同一编号在两个模型轮次中各出现一次，按步骤而非编号合并。 */
    @Test
    void RecordsOrderedAttemptsWithoutCredentials() throws Exception {
        String call = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"read_file","arguments":"{}"}}
                ]}}]}
                """;
        pendingCalls = call;
        followingReply = call;
        JsonNode task = Run(sessionId, "查两次", null, 200);
        String path = "tasks/" + task.get("taskId").stringValue() + "/steps";
        Api(path, "bad", null, null, 401);
        Api("tasks/missing/steps", "caller", null, null, 404);
        JsonNode steps = Api(path, "caller", null, null, 200).get("steps");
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

    /** 对步骤前后的写入分别注入故障，验证没有越过未提交的检查点。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void StopsAtFailedJournalTransaction() throws Exception {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        String trigger = "step_" + sessionId.replace("-", "");
        // 第一个任务在登记前停止，第二个任务在取得结果后回滚。
        for (String action : java.util.List.of("INSERT", "UPDATE")) {
            String id = sessionId + action;
            int previous = requests.get();
            JsonNode task;
            jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE " + action + " ON agent_task_step FOR EACH ROW "
                    + "BEGIN IF (SELECT session_id FROM agent_task WHERE task_id=NEW.task_id)='" + id + "' "
                    + "THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
            try {
                task = Api("tasks", "caller", "test", Body(id, "停止"), 202);
                Await(task, "RUNNING");
                application.close();
                scheduling = false;
                StartApplication();
                jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
                JsonNode attempts = Api("tasks/" + task.get("taskId").stringValue() + "/steps", "caller", null, null, 200);
                int expected = action.equals("INSERT") ? 0 : 1;
                assertEquals(expected, attempts.path("steps").size());
                assertEquals(previous + expected, requests.get());
                assertEquals(expected == 0 ? "PREPARE" : "CALL_MODEL", Await(task, "RUNNING").get("phase").stringValue());
            } finally {
                jdbc.execute("DROP TRIGGER " + trigger);
            }
            Restart();
            JsonNode result = Await(task, "SUCCEEDED");
            assertEquals(action.equals("UPDATE"), result.get("unconfirmedCost").booleanValue());
            assertEquals(action.equals("INSERT") ? 1 : 2, Steps(task).size());
            jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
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
                HandleMcp(exchange, request);
                return;
            }
            requests.incrementAndGet();
            lastInput = request;
            if (pauseMessage != null && pauseMessage.equals(request.path("messages").get(request.path("messages").size() - 1)
                    .path("content").stringValue(""))) {
                paused.countDown();
                try {
                    release.await(15, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }
            inputs.add(request);
            if (toolRounds > 0) {
                toolRounds--;
                Send(exchange, """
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
                var discovered = result.putArray("tools");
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
                break;
            case "tools/call":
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
                    Send(exchange, response.toString());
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

    /** 读取 task 的公开步骤。 */
    private JsonNode Steps(JsonNode task) throws Exception {
        return Api("tasks/" + task.get("taskId").stringValue() + "/steps", "caller", null, null, 200).get("steps");
    }

    /** 第八轮连续两次超时，重试保持原始输入、计费标记、轮次和队首。 */
    @Test
    void RetriesTheLastRoundWithoutToolsOrDoubleBilling() throws Exception {
        toolRounds = 7;
        failures.add(408);
        failures.add(408);
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","content":"完成"}}],
                 "usage":{"prompt_tokens":14,"completion_tokens":4}}
                """;
        JsonNode task = Api("tasks", "caller", "last", Body(sessionId, "重试"), 202);
        JsonNode result = Await(task, "SUCCEEDED");
        assertEquals(84, result.get("inputTokens").longValue());
        assertEquals(25, result.get("outputTokens").longValue());
        assertFalse(result.get("estimated").booleanValue());
        assertTrue(result.get("unconfirmedCost").booleanValue());
        assertEquals(10, inputs.size());
        assertFalse(inputs.get(7).has("tools"));
        assertEquals(inputs.get(7), inputs.get(8));
        assertEquals(inputs.get(8), inputs.get(9));
        JsonNode steps = Steps(task);
        assertEquals(17, steps.size());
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

    /** 暂时错误用满限额后放行，认证错误只执行一次。已开始过的重试不能取消。 */
    @Test
    void ExhaustsTransientFailuresButNeverRetriesAuthentication() throws Exception {
        failures.addAll(java.util.List.of(429, 503, 502, 500, 401));
        JsonNode task = Api("tasks", "caller", "one", Body(sessionId, "暂时失败"), 202);
        JsonNode next = Api("tasks", "caller", "two", Body(sessionId, "永久失败"), 202);
        String path = "tasks/" + task.get("taskId").stringValue();
        long deadline = System.nanoTime() + 5_000_000_000L;
        // 等到首次失败已提交且尚未开始重试。
        while (System.nanoTime() < deadline) {
            JsonNode current = Api(path, "caller", null, null, 200);
            if (current.has("nextRetryAt")) {
                break;
            }
            Thread.sleep(15);
        }
        assertTrue(Await(task, "PENDING").has("nextRetryAt"));
        Api(path + "/cancel", "caller", null, "{}", 409);
        Await(next, "PENDING");
        Await(task, "FAILED");
        Await(next, "FAILED");
        assertEquals(4, Steps(task).size());
        assertEquals(1, Steps(next).size());
    }

    /** 模拟远端已写入但连接中断，同轮第二项操作绝不能启动。 */
    private JsonNode LoseWrite() throws Exception {
        loseRemoteReply = true;
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"x","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}},
                {"id":"y","type":"function","function":{"name":"read_file","arguments":"{}"}}
                ]}}]}
                """;
        JsonNode task = Api("run", "caller", "write", Body(sessionId, "写入"), 202);
        assertEquals("UNKNOWN", task.path("status").stringValue());
        assertEquals(dropBeforeWrite ? 0 : 1, writes.get());
        assertEquals(1, requests.get());
        assertEquals(2, Steps(task).size());
        return task;
    }

    /** 未知写入暂停原会话，独立会话照常完成。 */
    @Test
    void BlocksOnlyTheSessionWithAnUnknownWrite() throws Exception {
        JsonNode task = LoseWrite();
        JsonNode next = Api("tasks", "caller", "next", Body(sessionId, "后续"), 202);
        Run(sessionId + "B", "其他会话", null, 200);
        Await(next, "PENDING");
        Await(task, "UNKNOWN");
        assertEquals(1, writes.get());
        assertEquals("UNKNOWN", Steps(task).get(1).get("status").stringValue());
    }

    /** 在第一轮请求超时后重新发现同名工具，模型仍使用原来的目录。 */
    private JsonNode Reconnect() throws Exception {
        failures.add(408);
        collidingNames = true;
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"original","type":"function","function":{"name":"mcp_note_read","arguments":"{\\"n\\":3}"}}
                ]}}]}
                """;
        return Api("tasks", "caller", "alias", Body(sessionId, "读取"), 202);
    }

    /** 别名互换后调用原工具，按原调用编号传入参数并释放两次会话。 */
    @Test
    void RebindsTheOriginalRemoteTool() throws Exception {
        Await(Reconnect(), "SUCCEEDED");
        assertEquals("note.read", remoteName);
        assertEquals("{\"n\":3}", remoteArguments);
        assertEquals(2, released);
        assertTrue(lastInput.toString().contains("original"));
    }

    /** 原工具已移除时，绝不调用占用旧别名的另一个工具。 */
    @Test
    void RejectsMissingRemoteTool() throws Exception {
        removeOriginal = true;
        Await(Reconnect(), "FAILED");
        assertEquals(0, writes.get());
        assertEquals(2, released);
    }

    /** 参数定义变动时中止调用。 */
    @Test
    void RejectsIncompatibleRemoteSchema() throws Exception {
        changeSchema = true;
        Await(Reconnect(), "FAILED");
        assertEquals(0, writes.get());
    }

    /** 开启调度，沿用本次的数据库和工作区重新启动应用。 */
    private void Restart() {
        application.close();
        scheduling = true;
        StartApplication();
    }

    /** 使用 action 和 step 指定触发故障的步骤及其写入时机，停机后保留已提交的现场。 */
    private JsonNode InterruptTools(String action, int step) throws Exception {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        Path skill = Files.createDirectories(workspace.resolve("skills/review")).resolve("SKILL.md");
        Files.writeString(skill, "原始技能");
        String trigger = "stop_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE " + action + " ON agent_task_step FOR EACH ROW "
                + "BEGIN IF NEW.step_no=" + step + " AND (SELECT session_id FROM agent_task WHERE task_id=NEW.task_id)='"
                + sessionId + "' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        collidingNames = true;
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                {"id":"a","type":"function","function":{"name":"write_file","arguments":"{\\"path\\":\\"n.txt\\",\\"content\\":\\"笔记\\"}"}},
                {"id":"b","type":"function","function":{"name":"read_file","arguments":"{\\"path\\":\\"n.txt\\"}"}},
                {"id":"c","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}
                ]}}],"usage":{"prompt_tokens":91,"completion_tokens":9}}
                """;
        JsonNode task;
        try {
            String body = Body(sessionId, "整理").replace("}", ",\"skill\":\"review\"}");
            task = Api("tasks", "caller", "multi", body, 202);
            Await(task, "RUNNING");
            StopScheduling();
        } finally {
            application.getBean(org.springframework.jdbc.core.JdbcTemplate.class).execute("DROP TRIGGER " + trigger);
        }
        Files.writeString(skill, "已修改");
        assertEquals(1, requests.get());
        return task;
    }

    /** 写文件、读文件均已完成，第三项登记失败。重启后只发远端请求及最后一轮模型请求。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void ResumesThirdToolAfterRestart() throws Exception {
        JsonNode task = InterruptTools("INSERT", 4);
        assertEquals(3, Steps(task).size());
        assertEquals(0, writes.get());
        Restart();
        Await(task, "SUCCEEDED");
        assertEquals(5, Steps(task).size());
        assertEquals(1, writes.get());
        assertEquals("note.read", remoteName);
        assertEquals(2, requests.get());
        assertTrue(lastInput.toString().contains("原始技能"));
        assertFalse(lastInput.toString().contains("已修改"));
        assertEquals("笔记", lastInput.get("messages").get(4).get("content").stringValue());
        assertEquals("c", lastInput.get("messages").get(5).get("tool_call_id").stringValue());
    }

    /** 读文件尝试未提交时允许重试，前一步写文件保持一次。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void RetriesInterruptedReadOnlyTool() throws Exception {
        JsonNode task = InterruptTools("UPDATE", 3);
        Restart();
        Await(task, "SUCCEEDED");
        JsonNode steps = Steps(task);
        assertEquals(6, steps.size());
        assertEquals(steps.get(2).get("operationId"), steps.get(3).get("operationId"));
        assertEquals(2, steps.get(3).get("attemptNo").intValue());
        assertEquals(1, writes.get());
    }

    /** 恢复目标端点不同，拒绝发送原服务的参数。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void RejectsChangedRemoteService() throws Exception {
        JsonNode task = InterruptTools("INSERT", 4);
        mcpPath = "/mcp?different";
        Restart();
        Await(task, "FAILED");
        assertEquals(0, writes.get());
    }

    /** 远端已成功、写回步骤失败，重启不能再执行已发出的写入。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void RecoversLostWriteAsUnknown() throws Exception {
        JsonNode task = InterruptTools("UPDATE", 4);
        Restart();
        Await(task, "UNKNOWN");
        Restart();
        Await(task, "UNKNOWN");
        assertEquals(1, writes.get());
        assertEquals(1, requests.get());
    }

    /** 只有管理员能补录已完成的操作结果，模型收到原编号和正文。 */
    @Test
    void ResolvesAnUnknownWriteWithoutReplayingIt() throws Exception {
        JsonNode task = LoseWrite();
        String path = "tasks/" + task.get("taskId").stringValue() + "/resolve";
        String confirmation = """
                {"decision":"CONFIRM","reason":"远端确认已完成","result":"已核对"}
                """;
        confirmation = ForAttempt(task, confirmation);
        Api(path, "caller", null, confirmation, 401);
        Api(path, null, null, confirmation, 401);
        Api(path, "invalid", null, confirmation, 401);
        Api("tasks/missing/resolve", "manager", null, confirmation, 404);
        Await(task, "UNKNOWN");
        Restart();
        Await(task, "UNKNOWN");
        assertEquals("PENDING", Api(path, "manager", null, confirmation, 200).get("status").stringValue());
        Await(task, "SUCCEEDED");
        Api(path, "manager", null, confirmation, 409);
        assertEquals(1, writes.get());
        JsonNode messages = lastInput.get("messages");
        assertEquals("已核对", messages.get(3).get("content").stringValue());
        assertEquals("x", messages.get(3).get("tool_call_id").stringValue());
        JsonNode attempt = Steps(task).get(1);
        assertEquals("CONFIRM", attempt.get("decision").stringValue());
        assertTrue(attempt.hasNonNull("resolvedAt"));
    }

    /** 管理员核实未执行且已停止后才可复用原操作编号重试。 */
    @Test
    void AllowsOnlyConfirmedSafeRetry() throws Exception {
        dropBeforeWrite = true;
        JsonNode task = LoseWrite();
        String path = "tasks/" + task.get("taskId").stringValue() + "/resolve";
        String retry = """
                {"decision":"RETRY","reason":"已核对原执行","notExecuted":true,"executionStopped":true,"safeToRetry":true}
                """;
        retry = ForAttempt(task, retry);
        Api(path, "manager", null, retry.replace("true", "false"), 400);
        Await(task, "UNKNOWN");
        dropBeforeWrite = false;
        loseRemoteReply = false;
        Api(path, "manager", null, retry, 200);
        Await(task, "SUCCEEDED");
        JsonNode steps = Steps(task);
        assertEquals("RETRY", steps.get(1).get("decision").stringValue());
        assertEquals(steps.get(1).get("operationId"), steps.get(2).get("operationId"));
        assertEquals(2, steps.get(2).get("attemptNo").intValue());
        assertEquals(1, writes.get());
    }

    /** 针对指定 path 并发提交管理员的核实结论 body。 */
    private java.util.concurrent.CompletableFuture<HttpResponse<String>> Decide(String path, String body) {
        HttpRequest request = Request(path, "manager", null, body);
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    /** 两人同时给出相反结论，仅一次生效。 */
    @Test
    void CommitsOneResolution() throws Exception {
        JsonNode task = LoseWrite();
        String path = "tasks/" + task.get("taskId").stringValue() + "/resolve";
        String positive = ForAttempt(task, """
                {"decision":"CONFIRM","reason":"已核对","result":"完成"}
                """);
        String negative = ForAttempt(task, """
                {"decision":"TERMINATE","reason":"停止"}
                """);
        var confirm = Decide(path, positive);
        var terminate = Decide(path, negative);
        boolean confirmed = confirm.get().statusCode() == 200;
        assertEquals(confirmed ? 409 : 200, terminate.get().statusCode());
        assertEquals(confirmed ? 200 : 409, confirm.get().statusCode());
        Await(task, confirmed ? "SUCCEEDED" : "FAILED");
        assertEquals(confirmed ? "CONFIRM" : "TERMINATE", Steps(task).get(1).get("decision").stringValue());
        assertEquals(1, writes.get());
    }

    /** 核实事务中推进队首失败时恢复原步骤，解除故障后终止并放行。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void RollsBackDecisionAndReleasesTerminatedHead() throws Exception {
        JsonNode task = LoseWrite();
        JsonNode next = Api("tasks", "caller", "next", Body(sessionId, "继续"), 202);
        String path = "tasks/" + task.get("taskId").stringValue() + "/resolve";
        String terminate = """
                {"decision":"TERMINATE","reason":"主动终止"}
                """;
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        terminate = ForAttempt(task, terminate);
        String trigger = "resolve_" + sessionId.replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_session_queue FOR EACH ROW "
                + "BEGIN IF OLD.session_id='" + sessionId + "' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='test'; END IF; END");
        try {
            Api(path, "manager", null, terminate, 500);
            Await(task, "UNKNOWN");
            Await(next, "PENDING");
            assertTrue(Steps(task).get(1).get("decision").isNull());
        } finally {
            jdbc.execute("DROP TRIGGER " + trigger);
        }
        Api(path, "manager", null, terminate, 200);
        Await(task, "FAILED");
        Await(next, "SUCCEEDED");
        assertEquals(1, writes.get());
    }

    /** 检查开启调度前创建的六张表与受理、问答和尝试唯一性。 */
    @Test
    void CreatesTaskTablesAndUniqueKeys() {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertEquals(6, jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
                AND table_name IN ('agent_session','agent_turn','agent_task','agent_task_step','agent_session_queue','agent_session_owner')
                """, Integer.class));
        var keys = jdbc.queryForList("""
                SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name IN ('agent_task','agent_task_step') AND non_unique=0
                GROUP BY table_name,index_name
                """, String.class);
        assertTrue(keys.containsAll(java.util.List.of("session_id,idempotency_key", "session_id,sequence_no",
                "turn_id", "task_id,step_no,attempt_no")), keys.toString());
    }

    /** 未分配的历史问答不能由请求认领，新任务只关联自己产生的问答和首次受理编号。 */
    @Test
    void ProtectsUnassignedHistoryAndLinksOnlyTheNewTurn() throws Exception {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        jdbc.update("INSERT INTO agent_session VALUES(?,?,?,0)", sessionId, "", "旧记忆");
        jdbc.update("""
                INSERT INTO agent_turn(session_id,trace_id,question,answer,steps,input_tokens,output_tokens,estimated)
                VALUES(?,UUID(),'原问题','原回答','',3,4,FALSE)
                """, sessionId);
        Run(sessionId, "新问题", null, 404);
        Api("tasks", "visitor", "old", Body(sessionId, "认领历史"), 404);
        assertEquals(0, requests.get());
        jdbc.update("INSERT INTO agent_session_owner(session_id,owner_id) VALUES(?,'alice')", sessionId);
        Api("run", "visitor", null, Body(sessionId, "读取历史"), 404);
        JsonNode current = Run(sessionId, "新问题", null, 200);
        assertTrue(lastInput.toString().contains("旧记忆"));
        assertTrue(lastInput.toString().contains("原回答"));
        Restart();
        Await(current, "SUCCEEDED");
        assertEquals(1, requests.get());
        jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM agent_turn WHERE session_id=?", Integer.class, sessionId));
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

    /** 完整快照超限时不发出请求，不留下虚假的尝试记录。 */
    @Test
    void RejectsOversizedCheckpointBeforeCalling() throws Exception {
        checkpointBytes = 128;
        Restart();
        JsonNode task = Api("tasks", "caller", "bounded", Body(sessionId, "限制"), 202);
        Await(task, "FAILED");
        assertEquals(0, requests.get());
        assertTrue(Steps(task).isEmpty());
    }

    /** 验证同一会话不同入口并发受理，首个同步调用超时后原任务不会再次执行。 */
    @Test
    void ConcurrentClientsShareOneExecution() throws Exception {
        pauseMessage = "共同提交";
        String body = Body(sessionId, pauseMessage);
        var sync = StartRequest("run", "cross", body);
        var async = StartRequest("tasks", "cross", body);
        assertTrue(paused.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(202, async.get().statusCode());
        assertEquals(202, sync.get().statusCode());
        JsonNode task = mapper.readTree(async.get().body());
        JsonNode other = mapper.readTree(sync.get().body());
        assertEquals(task.get("taskId"), other.get("taskId"));
        assertNotEquals(task.get("traceId"), other.get("traceId"));
        assertEquals(1, Api("sessions/" + sessionId + "/tasks", "caller", null, null, 200).get("tasks").size());
        release.countDown();
        Await(task, "SUCCEEDED");
        assertEquals(1, requests.get());
    }

    /** 将处理内容 body 与管理员实际查看的 task 当前步骤及尝试进行绑定。 */
    private String ForAttempt(JsonNode task, String body) throws Exception {
        JsonNode steps = Steps(task);
        JsonNode current = steps.get(steps.size() - 1);
        ObjectNode request = (ObjectNode) mapper.readTree(body);
        request.set("operationId", current.get("operationId"));
        request.set("attemptNo", current.get("attemptNo"));
        return request.toString();
    }

    /** 重试后若再次失去响应，旧核实请求不能替新的尝试作决定。 */
    @Test
    void RejectsStaleResolutionAfterAnotherLostReply() throws Exception {
        dropBeforeWrite = true;
        JsonNode task = LoseWrite();
        String path = "tasks/" + task.get("taskId").stringValue() + "/resolve";
        String retry = ForAttempt(task, """
                {"decision":"RETRY","reason":"已核对","notExecuted":true,"executionStopped":true,"safeToRetry":true}
                """);
        dropBeforeWrite = false;
        Api(path, "manager", null, retry, 200);
        Await(task, "UNKNOWN");
        Api(path, "manager", null, retry, 409);
        assertEquals(1, writes.get());
        assertEquals(2, Steps(task).get(2).get("attemptNo").intValue());
    }

    /** 模型回复含凭据时拒收正文，保留已知用量且不得写入问答。 */
    @Test
    void RejectsCredentialEchoes() throws Exception {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        // 逐一验证含上下文的短密钥和未经许可的认证头。
        for (String text : java.util.List.of("echo local value", "X-API-Key: leaked", "echo visitor value")) {
            pendingCalls = """
                    {"choices":[{"message":{"role":"assistant","content":"%s"}}],
                     "usage":{"prompt_tokens":23,"completion_tokens":5}}
                    """.formatted(text);
            JsonNode task = Api("tasks", "caller", UUID.randomUUID().toString(), Body(sessionId, "查询"), 202);
            JsonNode result = Await(task, "FAILED");
            JsonNode steps = Steps(task);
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
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM agent_turn WHERE session_id=?", Integer.class, sessionId));
    }

    /** 超限的回复仍计入估算用量，之前成功的轮次不重复累计，超时的费用保持待确认。 */
    @Test
    void KeepsUsageWhenModelCheckpointIsTooLarge() throws Exception {
        checkpointBytes = 32768;
        Restart();
        toolRounds = 1;
        failures.add(408);
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","content":"%s"}}]}
                """.formatted("x".repeat(checkpointBytes));
        JsonNode task = Api("tasks", "caller", "large-reply", Body(sessionId, "超限"), 202);
        JsonNode result = Await(task, "FAILED");
        JsonNode steps = Steps(task);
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

    /** 无法绑定正文或分页参数时也要有独立的请求编号。 */
    @Test
    void KeepsTraceForMalformedInput() throws Exception {
        JsonNode malformed = Api("tasks", "caller", "a", "{", 400);
        JsonNode invalid = Api("sessions/" + sessionId + "/tasks?limit=x", "caller", null, null, 400);
        assertTrue(malformed.hasNonNull("traceId"));
        assertTrue(invalid.hasNonNull("traceId"));
        assertNotEquals(malformed.get("traceId"), invalid.get("traceId"));
    }

    /** 截断回复中的已知用量也需记入本次尝试，空回复必须保留未知费用。 */
    @Test
    void KeepsUsageForRejectedModelReply() throws Exception {
        pendingCalls = """
                {"choices":[{"finish_reason":"length","message":{"role":"assistant","content":"片段"}}],
                "usage":{"prompt_tokens":23,"completion_tokens":5}}
                """;
        JsonNode first = Run(sessionId, "截断", null, 502);
        JsonNode attempt = Steps(first).get(0);
        assertEquals(23, attempt.get("inputTokens").intValue());
        assertEquals(5, attempt.get("outputTokens").intValue());
        assertFalse(attempt.get("unconfirmedCost").booleanValue());
        pendingCalls = "{";
        JsonNode second = Run(sessionId, "损坏", null, 502);
        assertTrue(second.get("unconfirmedCost").booleanValue());
        assertTrue(Steps(second).get(0).get("unconfirmedCost").booleanValue());
    }

    /** 请求一次远端操作。 */
    private void RequestRemoteCall() {
        pendingCalls = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                  {"id":"r","type":"function","function":{"name":"mcp_note_read","arguments":"{}"}}
                ]}}]}
                """;
    }

    /** 会话失效不允许客户端私自重放有副作用的请求。 */
    @Test
    void DoesNotReplayAnExpiredMcpCall() throws Exception {
        remoteFailure = 404;
        RequestRemoteCall();
        JsonNode task = Run(sessionId, "远端写入", null, 202);
        assertEquals("UNKNOWN", task.get("status").stringValue());
        assertEquals(0, writes.get());
    }

    /** 确认参数错误时按原编号把结果交回模型，不进入核实。 */
    @Test
    void PairsExplicitRemoteArgumentError() throws Exception {
        remoteFailure = -32602;
        RequestRemoteCall();
        Run(sessionId, "远端参数", null, 200);
        JsonNode result = lastInput.get("messages").get(3);
        assertEquals("r", result.get("tool_call_id").stringValue());
        assertTrue(result.get("content").stringValue().contains("失败"));
        assertEquals(0, writes.get());
    }

    /** 新的快照大小限制不能阻止管理员终止已经暂停的旧任务。 */
    @Test
    void CanTerminateAfterReducingCheckpointLimit() throws Exception {
        JsonNode task = LoseWrite();
        checkpointBytes = 128;
        Restart();
        String path = "tasks/" + task.get("taskId").stringValue() + "/resolve";
        String body = ForAttempt(task, """
                {"decision":"TERMINATE","reason":"停止"}
                """);
        Api(path, "manager", null, body, 200);
        Await(task, "FAILED");
    }

    /** 让领取事务持有队首行锁并停在状态更新处，再并发发出取消请求。 */
    @Test
    @EnabledIfEnvironmentVariable(named = "AGENT_TEST_FAULTS", matches = "true")
    void DoesNotCancelWhileClaimCommits() throws Exception {
        var jdbc = application.getBean(org.springframework.jdbc.core.JdbcTemplate.class);
        String trigger = "claim_" + sessionId.replace("-", "");
        String ready = "ready_" + sessionId;
        String gate = "gate_" + sessionId;
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE UPDATE ON agent_task FOR EACH ROW "
                + "BEGIN IF NEW.session_id='" + sessionId + "' AND OLD.status='PENDING' AND NEW.status='RUNNING' "
                + "THEN DO GET_LOCK('" + ready + "',0); DO GET_LOCK('" + gate + "',10); "
                + "DO RELEASE_LOCK('" + gate + "'); DO RELEASE_LOCK('" + ready + "'); END IF; END");
        try (var connection = application.getBean(javax.sql.DataSource.class).getConnection();
             var statement = connection.createStatement()) {
            statement.execute("SELECT GET_LOCK('" + gate + "',0)");
            try {
                JsonNode task = Api("tasks", "caller", "race", Body(sessionId, "启动竞争"), 202);
                long deadline = System.nanoTime() + 5_000_000_000L;
                // 只有调度线程进入领取事务的触发器后，才开始取消请求。
                while (jdbc.queryForObject("SELECT IS_USED_LOCK(?)", Long.class, ready) == null) {
                    assertTrue(System.nanoTime() < deadline);
                    Thread.sleep(10);
                }
                var cancel = StartRequest("tasks/" + task.get("taskId").stringValue() + "/cancel", "race", "{}");
                assertEquals(0, requests.get());
                assertFalse(cancel.isDone());
                statement.execute("SELECT RELEASE_LOCK('" + gate + "')");
                assertEquals(409, cancel.get().statusCode());
                Await(task, "SUCCEEDED");
                assertEquals(1, requests.get());
                assertEquals(1, Steps(task).size());
            } finally {
                statement.execute("SELECT RELEASE_LOCK('" + gate + "')");
            }
        } finally {
            jdbc.execute("DROP TRIGGER " + trigger);
        }
    }
}
