package com.xq.miniagent.tool;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * 在一次 Agent 请求内维护一个 MCP 会话，通过 HTTP 发现和调用远程工具。
 */
@Slf4j
public final class McpSession implements AutoCloseable {

    private static final String PROTOCOL_VERSION = "2025-06-18";
    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final int READ_TIMEOUT_MILLIS = 15_000;
    private static final int MAX_DISCOVERY_PAGES = 100;

    private final URL endpoint;
    private final String credential;
    private final int timeoutMillis;
    private final String revision;
    private final ObjectMapper objectMapper;
    private final McpResponseReader responseReader;
    private boolean initialized;
    private String sessionId;
    private int requestId;

    /**
     * 保存服务地址，首次请求工具时再连接。
     *
     * @param url MCP 的 HTTP 或 HTTPS 地址，空值表示关闭远程工具
     * @param objectMapper 用于读写 JSON 消息
     * @throws IllegalStateException 配置的服务地址格式或协议无效
     */
    public McpSession(String url, ObjectMapper objectMapper) {
        this(url, objectMapper, null, READ_TIMEOUT_MILLIS, null);
    }

    /** 为单个已获准版本创建会话。凭据只用于本服务请求，不进入工具身份或结果。 */
    public McpSession(String url, ObjectMapper objectMapper, String credential, int timeoutMillis, String revision) {
        this.credential = credential;
        this.timeoutMillis = timeoutMillis;
        this.revision = revision;
        this.objectMapper = objectMapper;
        this.responseReader = new McpResponseReader(objectMapper, timeoutMillis);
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
     * @throws IllegalStateException 请求失败、目录不合法或超过分页上限
     */
    public List<ToolDefinition> listTools() {
        List<ToolDefinition> tools = new ArrayList<>();
        if (endpoint == null) {
            return tools;
        }
        String nextCursor = null;
        // 依次读取各页，同时限制页数，防止异常游标使请求一直循环。
        for (int page = 1; page <= MAX_DISCOVERY_PAGES; page++) {
            JsonNode result = request("tools/list", new McpRequest.Discovery(nextCursor));
            appendDefinitions(result.path("tools"), tools);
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
            nextCursor = cursor.stringValue();
        }
        throw new IllegalStateException("MCP 工具列表超过 " + MAX_DISCOVERY_PAGES + " 页");
    }

    /** 保留分页发现的原始顺序，全部页加载后再由资源提供者统一检查重名和分配别名。 */
    private void appendDefinitions(JsonNode page, List<ToolDefinition> tools) {
        if (!page.isArray()) {
            throw new IllegalStateException("MCP 工具列表格式错误");
        }
        for (JsonNode tool : page) {
            if (!(tool instanceof ObjectNode definition) || tool.path("name").stringValue("").isBlank()
                    || !tool.path("inputSchema").isObject()) {
                throw new IllegalStateException("MCP 工具缺少名称或参数定义");
            }
            String name = definition.get("name").stringValue();
            tools.add(new ToolDefinition(name, definition.path("description").stringValue(name),
                    definition.get("inputSchema").toString()));
        }
    }

    /**
     * 使用 MCP 服务端登记的原始工具名执行一次操作。
     *
     * @param name 工具名
     * @param arguments 已解析的工具参数
     * @return 结构化结果的 JSON 字符串，或按顺序合并的文本
     * @throws ToolFailure 未配置地址，或服务端明确报告参数或执行错误
     * @throws UnknownToolOutcome 调用后未取得可确认的结果，禁止自动重发
     */
    public String call(String name, ObjectNode arguments) {
        if (endpoint == null) {
            throw new ToolFailure("尚未配置 MCP 服务地址");
        }
        JsonNode result;
        try {
            result = request("tools/call", new McpRequest.Invocation(name, arguments));
        } catch (ToolFailure exception) {
            throw new UnknownToolOutcome();
        }
        return extractToolResult(result);
    }

    /** 结果解析必须在请求的异常处理范围外，防止明确失败被误判为执行结果不明。 */
    private String extractToolResult(JsonNode result) {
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
    private <P> JsonNode request(String method, P params) {
        // 只有服务端对已建立的会话返回 404 才重试，超时后直接报错。
        for (int attempt = 1; attempt <= 2; attempt++) {
            if (!initialized) {
                initialize();
            }
            JsonNode result = post(method, params);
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
    private void initialize() {
        McpRequest.ClientInfo clientInfo = new McpRequest.ClientInfo("mini-agent-harness", "0.0.1");
        McpRequest.Initialization params = new McpRequest.Initialization(
                PROTOCOL_VERSION, objectMapper.createObjectNode(), clientInfo);
        JsonNode result = post("initialize", params);
        if (!PROTOCOL_VERSION.equals(result.path("protocolVersion").stringValue(null))) {
            throw new ToolFailure("MCP 服务未接受协议版本 " + PROTOCOL_VERSION);
        }
        if (!result.path("capabilities").path("tools").isObject()) {
            throw new ToolFailure("MCP 服务未声明工具能力");
        }
        post("notifications/initialized", objectMapper.createObjectNode());
        initialized = true;
    }

    /**
     * 打开一次 HTTP 连接。初始化之后传入协议版本和服务端分配的会话编号。
     *
     * @param firstRequest 是否正发送 initialize 请求
     * @return 带有超时限制和请求头的连接
     */
    private HttpURLConnection openConnection(boolean firstRequest) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(Math.min(timeoutMillis, CONNECT_TIMEOUT_MILLIS));
        connection.setReadTimeout(timeoutMillis);
        if (credential != null && !credential.isBlank()) {
            connection.setRequestProperty("Authorization", "Bearer " + credential);
        }
        connection.setRequestProperty("Accept", "application/json, text/event-stream");
        if (!firstRequest) {
            connection.setRequestProperty("MCP-Protocol-Version", PROTOCOL_VERSION);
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
    private <P> JsonNode post(String method, P params) {
        boolean firstRequest = method.equals("initialize");
        boolean notification = method.equals("notifications/initialized");
        // 通知不带编号，不占用后续请求的序列。
        Integer id = notification ? null : ++requestId;
        McpRequest<P> request = new McpRequest<>("2.0", method, params, id);
        HttpURLConnection connection = null;
        try {
            connection = openConnection(firstRequest);
            writeRequest(connection, request);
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
            try (InputStream input = connection.getInputStream()) {
                return responseReader.readResult(input, connection.getContentType(), request);
            }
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

    /** 按已编码的字节数发送定长请求，避免客户端缓存后自行重发可能有副作用的操作。 */
    private void writeRequest(HttpURLConnection connection, McpRequest<?> request) throws IOException {
        connection.setRequestMethod("POST");
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true);
        byte[] body = objectMapper.writeValueAsBytes(request);
        connection.setFixedLengthStreamingMode(body.length);
        try (OutputStream outputStream = connection.getOutputStream()) {
            outputStream.write(body);
        }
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
            connection = openConnection(false);
            connection.setRequestMethod("DELETE");
            int status = connection.getResponseCode();
            if ((status < 200 || status >= 300) && status != 404 && status != 405) {
                log.warn("MCP 释放会话返回 HTTP {}", status);
            }
        } catch (IOException exception) {
            log.warn("MCP 释放会话时连接失败或超时");
        } finally {
            sessionId = null;
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** 用完整端点的摘要区分服务，避免在检查点中保留 URL 内可能携带的连接信息。 */
    public String serviceId() {
        if (revision != null) {
            return revision;
        }
        try {
            byte[] address = endpoint.toExternalForm().getBytes(StandardCharsets.UTF_8);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(address);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("无法标识 MCP 服务。", exception);
        }
    }
}
