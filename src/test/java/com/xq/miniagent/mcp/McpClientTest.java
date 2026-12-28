package com.xq.miniagent.mcp;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xq.miniagent.tool.McpSession;
import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.tool.ToolFailure;
import com.xq.miniagent.tool.UnknownToolOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 使用本机 HTTP 服务验证请求顺序、会话恢复、响应配对和释放，不依赖数据库。 */
class McpClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Queue<String> responses = new ConcurrentLinkedQueue<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<JsonNode> messages = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private McpClient client;
    private int sessionNumber;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        client = new McpClient("http://127.0.0.1:" + server.getAddress().getPort(), mapper);
    }

    @AfterEach
    void tearDown() {
        try {
            client.close();
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("公开客户端与任务内会话使用相同的服务标识，计算标识不连接远端")
    void sharesEndpointIdentityWithTaskSessions() {
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        try (McpSession same = new McpSession(endpoint, mapper);
             McpSession other = new McpSession(endpoint + "/other", mapper)) {
            assertEquals(client.ServiceId(), same.serviceId());
            assertNotEquals(client.ServiceId(), other.serviceId());
            assertTrue(client.ServiceId().matches("[0-9a-f]{64}"));
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    @DisplayName("初始化通知不带 id，下一次调用携带连续编号、原始工具名和嵌套参数")
    void sendsOnlyProtocolFieldsAndConsecutiveRequestIds() {
        responses.add("""
                {"result":{"content":[]}}
                """);

        assertEquals("", client.Call("note.read", mapper.createObjectNode().put("n", 3)));

        assertEquals(mapper.readTree("""
                {"jsonrpc":"2.0","method":"initialize","id":1,"params":{
                  "protocolVersion":"2025-06-18","capabilities":{},
                  "clientInfo":{"name":"mini-agent-harness","version":"0.0.1"}}}
                """), messages.get(0));
        assertEquals(mapper.readTree("""
                {"jsonrpc":"2.0","method":"notifications/initialized","params":{}}
                """), messages.get(1));
        assertEquals(mapper.readTree("""
                {"jsonrpc":"2.0","method":"tools/call","id":2,"params":{"name":"note.read","arguments":{"n":3}}}
                """), messages.get(2));
    }

    @Test
    @DisplayName("分页发现时会话过期只重建一次，保留游标和前页定义，重复关闭只释放最后的会话")
    void renewsOnlyExpiredDiscoverySession() {
        responses.add("""
                {"result":{"tools":[{"name":"read","inputSchema":{}}],"nextCursor":"page-2"}}
                """);
        responses.add("404");
        responses.add("""
                {"result":{"tools":[{"name":"write","description":"写入","inputSchema":{}}]}}
                """);

        List<ToolDefinition> tools = client.ListTools();
        client.close();
        client.close();

        assertEquals(List.of(new ToolDefinition("read", "read", "{}"),
                new ToolDefinition("write", "写入", "{}")), tools);
        assertEquals(mapper.createObjectNode(), messages.get(2).path("params"));
        assertEquals(mapper.createObjectNode().put("cursor", "page-2"), messages.get(3).path("params"));
        assertEquals(List.of("initialize", "notifications/initialized:s1", "tools/list:s1",
                "tools/list:s1:page-2", "initialize", "notifications/initialized:s2", "tools/list:s2:page-2",
                "DELETE:s2"), requests);
    }

    @Test
    @DisplayName("工具发现连续两次报告会话过期后立即停止，不再建立第三个会话")
    void boundsDiscoveryRetries() {
        responses.add("404");
        responses.add("404");

        assertThrows(ToolFailure.class, client::ListTools);

        assertEquals(List.of("initialize", "notifications/initialized:s1", "tools/list:s1",
                "initialize", "notifications/initialized:s2", "tools/list:s2"), requests);
    }

    @Test
    @DisplayName("调用时会话过期不重发远端操作，结果不明也要释放原会话")
    void doesNotReplayCallOnExpiredSession() {
        responses.add("404");

        assertThrows(UnknownToolOutcome.class, () -> client.Call("write", mapper.createObjectNode()));
        client.close();

        assertEquals(List.of("initialize", "notifications/initialized:s1", "tools/call:s1", "DELETE:s1"), requests);
    }

    @Test
    @DisplayName("字符串编号不能匹配数字请求，协议版本错误时不能把响应当作成功结果")
    void rejectsMismatchedEnvelopes() {
        responses.add("""
                {"id":"2","result":{"content":[]}}
                """);
        responses.add("""
                {"jsonrpc":"1.0","result":{"content":[]}}
                """);

        assertThrows(UnknownToolOutcome.class, () -> client.Call("write", mapper.createObjectNode()));
        assertThrows(UnknownToolOutcome.class, () -> client.Call("write", mapper.createObjectNode()));

        assertEquals(List.of("initialize", "notifications/initialized:s1", "tools/call:s1", "tools/call:s1"),
                requests);
    }

    @Test
    @DisplayName("仅明确的参数错误能反馈给模型，其他协议错误按结果不明处理且不泄露远端正文")
    void distinguishesArgumentFailureFromUncertainResult() {
        responses.add("""
                {"error":{"code":-32602,"message":"private-content"}}
                """);
        responses.add("""
                {"error":{"code":-32603,"message":"private-content"}}
                """);

        ToolFailure failure = assertThrows(ToolFailure.class, () -> client.Call("write", mapper.createObjectNode()));
        UnknownToolOutcome unknown = assertThrows(UnknownToolOutcome.class,
                () -> client.Call("write", mapper.createObjectNode()));

        assertFalse(failure.getMessage().contains("private-content"));
        assertFalse(unknown.getMessage().contains("private-content"));
        assertEquals(2, requests.stream().filter("tools/call:s1"::equals).count());
    }

    @Test
    @DisplayName("事件流忽略通知与其他请求，支持多行数据并按顺序拼接文本，结构化结果优先")
    void readsOnlyCorrespondingEvent() {
        responses.add("""
                : ping

                data: {"jsonrpc":"2.0","id":$id,"method":"notifications/message"}

                data: {"jsonrpc":"2.0","id":999,"result":{"content":[]}}

                data: {"jsonrpc":"2.0","id":$id,
                data: "result":{"content":[{"type":"text","text":"甲"},{"type":"image"},{"type":"text","text":"乙"}]}}

                """);
        responses.add("""
                {"result":{"structuredContent":{"count":2},"content":[{"type":"text","text":"忽略"}]}}
                """);

        assertEquals("甲\n乙", client.Call("read", mapper.createObjectNode()));
        assertEquals("{\"count\":2}", client.Call("read", mapper.createObjectNode()));
    }

    /** 自动完成握手，按收到的原始请求顺序消耗模拟响应，记录可断言的会话与游标。 */
    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String session = exchange.getRequestHeaders().getFirst("Mcp-Session-Id");
            if ("DELETE".equals(exchange.getRequestMethod())) {
                requests.add("DELETE:" + session);
                exchange.sendResponseHeaders(204, -1);
                return;
            }
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            messages.add(request);
            String method = request.path("method").stringValue();
            String cursor = request.path("params").path("cursor").stringValue(null);
            requests.add(method + (session == null ? "" : ":" + session) + (cursor == null ? "" : ":" + cursor));
            if ("notifications/initialized".equals(method)) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            String response;
            if ("initialize".equals(method)) {
                exchange.getResponseHeaders().set("Mcp-Session-Id", "s" + ++sessionNumber);
                response = """
                        {"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}}}}
                        """;
            } else {
                response = responses.remove();
            }
            send(exchange, request.path("id"), response);
        }
    }

    private void send(HttpExchange exchange, JsonNode id, String response) throws IOException {
        if ("404".equals(response)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }
        boolean stream = response.startsWith(":");
        byte[] bytes;
        if (stream) {
            bytes = response.replace("$id", id.toString()).getBytes(StandardCharsets.UTF_8);
        } else {
            ObjectNode envelope = mapper.createObjectNode().put("jsonrpc", "2.0");
            envelope.set("id", id);
            envelope.setAll(mapper.readValue(response, ObjectNode.class));
            bytes = mapper.writeValueAsBytes(envelope);
        }
        String type = stream ? "text/event-stream; charset=utf-8" : "application/json";
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
