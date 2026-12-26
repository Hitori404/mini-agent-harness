package com.xq.miniagent.mcp;

import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.tool.ToolFailure;
import com.xq.miniagent.tool.UnknownToolOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 在一次 Agent 请求内维护一个 MCP 会话，通过 HTTP 发现和调用远程工具。
 */
public class McpClient implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(McpClient.class);
    private static final String protocolVersion = "2025-06-18";
    private static final int readTimeoutMillis = 15000;

    private final URL endpoint;
    private final ObjectMapper objectMapper;
    private boolean initialized;
    private String sessionId;
    private int requestId;

    /**
     * 保存服务地址，首次请求工具时再连接。
     *
     * @param url MCP 的 HTTP 或 HTTPS 地址，空值表示关闭远程工具
     * @param objectMapper 用于读写 JSON 消息
     */
    public McpClient(String url, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        if (url == null || url.isBlank()) {
            endpoint = null;
            return;
        }
        try {
            URI uri = URI.create(url.trim());
            if (uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme()))) {
                throw new IllegalStateException("MCP 服务需要有效的 HTTP 或 HTTPS 地址");
            }
            endpoint = uri.toURL();
        } catch (IllegalArgumentException | IOException exception) {
            throw new IllegalStateException("MCP 服务地址格式错误");
        }
    }

    /**
     * 按服务端给出的游标读取全部工具。
     *
     * @return 含名称、参数定义及可选描述的工具列表，未配置地址时返回空列表
     */
    public List<ToolDefinition> ListTools() {
        List<ToolDefinition> tools = new ArrayList<>();
        if (endpoint == null) {
            return tools;
        }
        ObjectNode params = objectMapper.createObjectNode();
        // 依次读取各页，同时限制页数，防止异常游标使请求一直循环。
        for (int page = 1; page <= 100; page++) {
            JsonNode result = Request("tools/list", params);
            if (!result.path("tools").isArray()) {
                throw new IllegalStateException("MCP 工具列表格式错误");
            }
            // 检查本页每个工具的名称和参数定义，供注册时使用。
            for (JsonNode tool : result.get("tools")) {
                if (!(tool instanceof ObjectNode definition) || tool.path("name").stringValue("").isBlank()
                        || !tool.path("inputSchema").isObject()) {
                    throw new IllegalStateException("MCP 工具缺少名称或参数定义");
                }
                String name = definition.get("name").stringValue();
                tools.add(new ToolDefinition(name, definition.path("description").stringValue(name),
                        definition.get("inputSchema").toString()));
            }
            JsonNode cursor = result.path("nextCursor");
            if (cursor.isMissingNode() || cursor.isNull()) {
                return tools;
            }
            if (!cursor.isString()) {
                throw new IllegalStateException("MCP 工具列表的分页游标格式错误");
            }
            if (cursor.stringValue().isEmpty()) {
                return tools;
            }
            params.put("cursor", cursor.stringValue());
        }
        throw new IllegalStateException("MCP 工具列表超过 100 页");
    }

    /**
     * 使用 MCP 服务端登记的原始工具名执行一次操作。
     *
     * @param name 工具名
     * @param arguments 已解析的工具参数
     * @return 结构化结果的 JSON 字符串，或按顺序合并的文本
     */
    public String Call(String name, ObjectNode arguments) {
        if (endpoint == null) {
            throw new ToolFailure("尚未配置 MCP 服务地址");
        }
        ObjectNode params = objectMapper.createObjectNode();
        params.put("name", name);
        params.set("arguments", arguments);
        JsonNode result;
        try {
            result = Request("tools/call", params);
        } catch (ToolFailure exception) {
            throw new UnknownToolOutcome();
        }
        if (result.path("isError").booleanValue(false)) {
            throw new ToolFailure("MCP 工具报告执行失败");
        }
        if (result.path("structuredContent").isObject()) {
            return result.get("structuredContent").toString();
        }
        JsonNode content = result.path("content");
        if (!content.isArray()) {
            throw new UnknownToolOutcome();
        }
        List<String> text = new ArrayList<>();
        // 保留工具返回的文本顺序，跳过图片等无法作为文本展示的内容。
        for (JsonNode part : content) {
            if ("text".equals(part.path("type").stringValue(null)) && part.path("text").isString()) {
                text.add(part.get("text").stringValue());
            }
        }
        if (!content.isEmpty() && text.isEmpty()) {
            throw new UnknownToolOutcome();
        }
        return String.join("\n", text);
    }

    /**
     * 首次连接时协商工具能力。仅发现工具时允许重新初始化过期会话，工具调用不得自行重发。
     *
     * @param method tools/list 或 tools/call
     * @param params 当前方法的参数
     * @return 对应请求的结果对象
     */
    private JsonNode Request(String method, ObjectNode params) {
        // 只有服务端对已建立的会话返回 404 才重试，超时后直接报错。
        for (int attempt = 1; attempt <= 2; attempt++) {
            if (!initialized) {
                Initialize();
            }
            JsonNode result = Post(method, params);
            if (result != null) {
                return result;
            }
            if ("tools/call".equals(method)) {
                throw new UnknownToolOutcome();
            }
            initialized = false;
            sessionId = null;
        }
        throw new ToolFailure("MCP 会话已过期，重新建立会话后仍无法使用");
    }

    /**
     * 发送客户端信息，核对服务协议和工具能力，通知服务开始处理请求。
     */
    private void Initialize() {
        ObjectNode params = objectMapper.createObjectNode();
        params.put("protocolVersion", protocolVersion);
        params.putObject("capabilities");
        ObjectNode clientInfo = params.putObject("clientInfo");
        clientInfo.put("name", "mini-agent-harness");
        clientInfo.put("version", "0.0.1");
        JsonNode result = Post("initialize", params);
        if (!protocolVersion.equals(result.path("protocolVersion").stringValue(null))) {
            throw new ToolFailure("MCP 服务未接受协议版本 " + protocolVersion);
        }
        if (!result.path("capabilities").path("tools").isObject()) {
            throw new ToolFailure("MCP 服务未声明工具能力");
        }
        Post("notifications/initialized", objectMapper.createObjectNode());
        initialized = true;
    }

    /**
     * 打开一次 HTTP 连接。初始化之后传入协议版本和服务端分配的会话编号。
     *
     * @param firstRequest 是否正发送 initialize 请求
     * @return 带有超时限制和请求头的连接
     */
    private HttpURLConnection OpenConnection(boolean firstRequest) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(readTimeoutMillis);
        connection.setRequestProperty("Accept", "application/json, text/event-stream");
        if (!firstRequest) {
            connection.setRequestProperty("MCP-Protocol-Version", protocolVersion);
            if (sessionId != null) {
                connection.setRequestProperty("Mcp-Session-Id", sessionId);
            }
        }
        return connection;
    }

    /**
     * 发送 JSON-RPC 消息，检查响应状态、请求编号及结果类型。
     *
     * @param method MCP 方法名
     * @param params 方法参数
     * @return result 对象。通知已接收或既有会话过期时返回 null
     */
    private JsonNode Post(String method, ObjectNode params) {
        boolean firstRequest = method.equals("initialize");
        boolean notification = method.equals("notifications/initialized");
        ObjectNode request = objectMapper.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("method", method);
        request.set("params", params);
        if (!notification) {
            requestId++;
            request.put("id", requestId);
        }
        HttpURLConnection connection = null;
        try {
            connection = OpenConnection(firstRequest);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setDoOutput(true);
            byte[] body = objectMapper.writeValueAsBytes(request);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream outputStream = connection.getOutputStream()) {
                outputStream.write(body);
            }
            int status = connection.getResponseCode();
            if (status == 404 && initialized && sessionId != null) {
                return null;
            }
            if (notification && status == 202) {
                return null;
            }
            if (status != 200 || notification) {
                throw new ToolFailure("MCP " + method + " 返回异常 HTTP 状态码 " + status);
            }
            if (firstRequest) {
                String assignedId = connection.getHeaderField("Mcp-Session-Id");
                if (assignedId != null && !assignedId.matches("[!-~]+")) {
                    throw new ToolFailure("MCP 服务返回了无效的会话编号");
                }
                sessionId = assignedId;
            }
            return ReadResult(connection, request);
        } catch (JacksonException exception) {
            throw new ToolFailure("MCP " + method + " 的 JSON 格式错误");
        } catch (IOException exception) {
            throw new ToolFailure("MCP " + method + " 连接失败或超时");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /**
     * 检查响应是否属于当前请求，并提取服务返回的结果。
     *
     * @param connection 当前请求使用的连接
     * @param request 已发出的 JSON-RPC 请求
     * @return 与请求编号匹配的结果对象
     */
    private JsonNode ReadResult(HttpURLConnection connection, ObjectNode request) throws IOException {
        try (InputStream inputStream = connection.getInputStream()) {
            JsonNode response = ReadResponse(inputStream, connection.getContentType());
            if (!"2.0".equals(response.path("jsonrpc").stringValue(null))
                    || !request.get("id").equals(response.get("id"))) {
                throw new ToolFailure("MCP 响应的协议或请求编号不匹配");
            }
            if ("tools/call".equals(request.path("method").stringValue(""))
                    && response.path("error").path("code").intValue(0) == -32602 && !response.has("result")) {
                return objectMapper.createObjectNode().put("isError", true);
            }
            if (response.has("error") || !response.path("result").isObject()) {
                throw new ToolFailure("MCP " + request.get("method").stringValue() + " 请求失败或结果格式错误");
            }
            return response.get("result");
        }
    }

    /**
     * 读取 JSON 对象，或从事件流中取出与当前请求对应的响应。
     *
     * @param inputStream 服务端响应流
     * @param contentType 响应声明的媒体类型
     * @return 当前请求的 JSON-RPC 响应
     */
    private JsonNode ReadResponse(InputStream inputStream, String contentType) throws IOException {
        if (contentType == null) {
            throw new ToolFailure("MCP 响应缺少内容类型");
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        if (mediaType.equalsIgnoreCase("application/json")) {
            return objectMapper.readTree(inputStream);
        }
        if (!mediaType.equalsIgnoreCase("text/event-stream")) {
            throw new ToolFailure("MCP 响应需要 JSON 或事件流");
        }
        BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
        long deadline = System.nanoTime() + readTimeoutMillis * 1_000_000L;
        StringBuilder data = new StringBuilder();
        // 收集同一事件的多行数据，略过心跳和通知，收到本次响应后立即返回。
        while (System.nanoTime() < deadline) {
            String line = reader.readLine();
            if (line == null) {
                break;
            }
            if (line.startsWith("data:")) {
                data.append(line.substring(5)).append('\n');
            } else if (line.isEmpty() && !data.isEmpty()) {
                JsonNode event = objectMapper.readTree(data.toString());
                if (!event.has("method") && event.path("id").intValue(-1) == requestId) {
                    return event;
                }
                data.setLength(0);
            }
        }
        throw new ToolFailure("MCP 事件流未返回当前请求的结果");
    }

    /**
     * 释放当前会话。远程清理失败时记录状态，保留已经取得的工具结果。
     */
    @Override
    public void close() {
        initialized = false;
        if (sessionId == null) {
            return;
        }
        HttpURLConnection connection = null;
        try {
            connection = OpenConnection(false);
            connection.setRequestMethod("DELETE");
            int status = connection.getResponseCode();
            if ((status < 200 || status >= 300) && status != 404 && status != 405) {
                logger.warn("MCP 释放会话返回 HTTP {}", status);
            }
        } catch (IOException exception) {
            logger.warn("MCP 释放会话时连接失败或超时");
        } finally {
            sessionId = null;
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** 用完整端点的摘要区分服务，避免在检查点中保留 URL 内可能携带的连接信息。 */
    public String ServiceId() {
        try {
            byte[] address = endpoint.toExternalForm().getBytes(StandardCharsets.UTF_8);
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(address);
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法标识 MCP 服务。");
        }
    }
}
