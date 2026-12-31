package com.xq.miniagent.tool;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.FilterInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** 解析 MCP 的 JSON 和事件流响应，按当前 JSON-RPC 请求核对协议、编号和错误类型。 */
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
final class McpResponseReader {

    private static final int INVALID_PARAMS = -32602;

    private final ObjectMapper objectMapper;
    private final int readTimeoutMillis;

    /**
     * 提取与 request 配对的结果对象。仅明确的参数拒绝可作为工具失败反馈给模型，
     * 其他协议错误由调用方按操作是否可能已经生效处理。
     */
    JsonNode readResult(InputStream input, String contentType, McpRequest<?> request) throws IOException {
        int requestId = request.id();
        JsonNode response = readResponse(new Limited(input), contentType, requestId);
        // 保持 JSON 节点类型严格相等，字符串 "2" 不能冒充数字 2。
        if (!request.jsonrpc().equals(response.path("jsonrpc").stringValue(null))
                || !objectMapper.getNodeFactory().numberNode(requestId).equals(response.get("id"))) {
            throw new ToolFailure("MCP 响应的协议或请求编号不匹配");
        }
        String method = request.method();
        if ("tools/call".equals(method) && response.path("error").path("code").intValue(0) == INVALID_PARAMS
                && !response.has("result")) {
            return objectMapper.createObjectNode().put("isError", true);
        }
        if (response.has("error") || !response.path("result").isObject()) {
            throw new ToolFailure("MCP " + method + " 请求失败或结果格式错误");
        }
        return response.get("result");
    }

    /** 限制响应总字节，长行、分页内单个定义及 JSON 大结果同样受限。 */
    private static final class Limited extends FilterInputStream {
        private int remaining = 8 * 1024 * 1024;

        private Limited(InputStream input) {
            super(input);
        }

        /** {@inheritDoc} */
        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1 && --remaining < 0) {
                throw new IOException("MCP 响应过大");
            }
            return value;
        }

        /** {@inheritDoc} */
        @Override
        public int read(byte[] data, int offset, int length) throws IOException {
            int count = super.read(data, offset, Math.min(remaining + 1, length));
            if (count > 0 && (remaining -= count) < 0) {
                throw new IOException("MCP 响应过大");
            }
            return count;
        }
    }

    private JsonNode readResponse(InputStream input, String contentType, int requestId) throws IOException {
        if (contentType == null) {
            throw new ToolFailure("MCP 响应缺少内容类型");
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        if (mediaType.equalsIgnoreCase("application/json")) {
            return objectMapper.readTree(input);
        }
        if (!mediaType.equalsIgnoreCase("text/event-stream")) {
            throw new ToolFailure("MCP 响应需要 JSON 或事件流");
        }
        return readEventStream(input, requestId);
    }

    /** 同一事件的多行数据以空行结束。跳过心跳、通知和其他请求的响应，限制连续读流的总时间。 */
    private JsonNode readEventStream(InputStream input, int requestId) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readTimeoutMillis);
        StringBuilder data = new StringBuilder();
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
}
