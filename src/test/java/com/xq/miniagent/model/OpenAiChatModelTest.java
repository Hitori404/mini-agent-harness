package com.xq.miniagent.model;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.xq.miniagent.tool.ToolCall;
import com.xq.miniagent.tool.ToolDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用回环 HTTP 服务固定 Chat Completions 的报文、失败分类和用量口径。 */
@DisplayName("模型客户端协议与计费")
class OpenAiChatModelTest {

    private static final List<ChatMessage> QUESTION = List.of(ChatMessage.Text("user", "现在几点？"));
    private static final String ANSWER = """
            {"role":"assistant","content":"已完成"}
            """.strip();
    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;
    private OpenAiChatModel model;
    private volatile int status = 200;
    private volatile String response;
    private volatile String request;
    private volatile String authorization;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat", this::reply);
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat";
        model = new OpenAiChatModel(mapper, url, "script", "test-only");
    }

    @AfterEach
    void stopServer() {
        try {
            model.close();
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("请求保留工具调用编号、空正文和参数结构，响应只采用第一条候选")
    void preservesToolProtocolAndSelectsFirstChoice() {
        ToolCall call = new ToolCall("c1", "note", "{\"id\":1}");
        List<ChatMessage> messages = List.of(new ChatMessage("assistant", null, List.of(call), null),
                ChatMessage.ToolOutput("c1", "笔记"));
        List<ToolDefinition> tools = List.of(new ToolDefinition("note", "查询笔记", "{\"type\":\"object\"}"));
        response = """
                {"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
                  {"id":"c2","type":"function","function":{"name":"note","arguments":"{}"}}]}},
                  {"message":{"role":"assistant","content":"第二条"}}],
                  "usage":{"prompt_tokens":17,"completion_tokens":4}}
                """;

        long estimate = model.EstimateInput(messages, tools);
        assertNull(request);
        ModelReply reply = model.Chat(messages, tools);

        assertEquals("Bearer test-only", authorization);
        JsonNode body = mapper.readTree(request);
        assertEquals(TokenCounter.Estimate(body.path("messages").toString())
                + TokenCounter.Estimate(body.path("tools").toString()), estimate);
        assertEquals("script", body.path("model").stringValue());
        JsonNode assistant = body.path("messages").path(0);
        assertTrue(assistant.path("content").isNull());
        JsonNode encodedCall = assistant.path("tool_calls").path(0);
        assertEquals("c1", encodedCall.path("id").stringValue());
        assertEquals("function", encodedCall.path("type").stringValue());
        assertEquals(call.argumentsJson(), encodedCall.path("function").path("arguments").stringValue());
        assertEquals("c1", body.path("messages").path(1).path("tool_call_id").stringValue());
        JsonNode function = body.path("tools").path(0).path("function");
        assertEquals("note", function.path("name").stringValue());
        assertEquals("object", function.path("parameters").path("type").stringValue());
        ChatMessage expected = new ChatMessage("assistant", null, List.of(new ToolCall("c2", "note", "{}")), null);
        assertEquals(new ModelReply(expected, 17, 4, false), reply);
    }

    @Test
    @DisplayName("未提供工具时省略 tools，负数或溢出的用量仅估算无效一侧")
    void estimatesOnlyInvalidCounts() {
        response = """
                {"choices":[{"message":%s}],"usage":{"prompt_tokens":-1,"completion_tokens":7}}
                """.formatted(ANSWER);
        ModelReply estimatedInput = model.Chat(QUESTION, List.of());
        assertEquals(Set.of("model", "messages"), Set.copyOf(mapper.readTree(request).propertyNames()));
        assertTrue(estimatedInput.estimated());
        assertEquals(TokenCounter.Estimate(request), estimatedInput.inputTokens());
        assertEquals(7, estimatedInput.outputTokens());

        response = """
                {"choices":[{"message":%s}],"usage":{"prompt_tokens":0,"completion_tokens":9223372036854775808}}
                """.formatted(ANSWER);
        ModelReply estimatedOutput = model.Chat(QUESTION, List.of());
        assertTrue(estimatedOutput.estimated());
        assertEquals(0, estimatedOutput.inputTokens());
        assertEquals(TokenCounter.Estimate(ANSWER), estimatedOutput.outputTokens());
    }

    @Test
    @DisplayName("同一轮的工具编号重复时整轮拒收，保留已知用量且不带出参数")
    void rejectsDuplicateCallsWithoutExposingArguments() {
        response = """
                {"choices":[{"message":{"role":"assistant","tool_calls":[
                  {"id":"same","type":"function","function":{"name":"note","arguments":"private-value"}},
                  {"id":"same","type":"function","function":{"name":"note","arguments":"{}"}}]}}],
                  "usage":{"prompt_tokens":45,"completion_tokens":"8"}}
                """;

        RejectedModelReply failure = assertThrows(RejectedModelReply.class, () -> model.Chat(QUESTION, List.of()));

        assertEquals(45L, failure.Input());
        assertNull(failure.Output());
        assertTrue(failure.UnconfirmedCost());
        assertFalse(failure.Estimated());
        assertFalse(failure.RejectedByCheckpoint());
        assertFalse(failure.getMessage().contains("private-value"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"length", "content_filter", "tool_calls"})
    @DisplayName("截断、过滤或缺失工具调用时拒收回复，已知的输入和输出仍可计费")
    void rejectsIncompleteReplyAndPreservesReportedUsage(String finishReason) {
        response = """
                {"choices":[{"finish_reason":"%s","message":%s}],"usage":{"prompt_tokens":13,"completion_tokens":3}}
                """.formatted(finishReason, ANSWER);
        RejectedModelReply failure = assertThrows(RejectedModelReply.class, () -> model.Chat(QUESTION, List.of()));
        assertEquals(13L, failure.Input());
        assertEquals(3L, failure.Output());
        assertFalse(failure.UnconfirmedCost());
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "private-value", "{}", "{\"choices\":[{\"message\":{\"role\":\"user\"}}]}"})
    @DisplayName("空白、非 JSON 或缺少助手消息时不泄露正文，也不伪造用量")
    void rejectsMalformedReplyWithoutUsage(String body) {
        response = body;
        RejectedModelReply failure = assertThrows(RejectedModelReply.class, () -> model.Chat(QUESTION, List.of()));
        assertNull(failure.Input());
        assertNull(failure.Output());
        assertTrue(failure.UnconfirmedCost());
        assertFalse(failure.getMessage().contains("private-value"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"content\":12}",
            "{\"content\":\"看似合法的回复\",\"tool_calls\":{}}",
            "{\"tool_calls\":[{\"id\":\"a\",\"type\":\"function\",\"function\":{\"name\":\"note\",\"arguments\":{}}}]}"
    })
    @DisplayName("模型正文、工具列表和参数类型错误时，禁止隐式转换后继续执行")
    void rejectsCoercionOfMessageFields(String fields) {
        ObjectNode message = (ObjectNode) mapper.readTree(fields);
        message.put("role", "assistant");
        response = """
                {"choices":[{"message":%s}],"usage":{"prompt_tokens":19}}
                """.formatted(message);
        RejectedModelReply failure = assertThrows(RejectedModelReply.class, () -> model.Chat(QUESTION, List.of()));
        assertEquals(19L, failure.Input());
        assertNull(failure.Output());
    }

    @ParameterizedTest
    @CsvSource({"408,true", "429,false", "500,true", "502,true", "503,true", "504,true"})
    @DisplayName("可重试状态仅限流视为未计费，错误消息不含服务响应")
    void classifiesTransientFailures(int httpStatus, boolean unconfirmedCost) {
        status = httpStatus;
        response = "private-value";
        TemporaryModelFailure failure = assertThrows(TemporaryModelFailure.class,
                () -> model.Chat(QUESTION, List.of()));
        assertEquals(unconfirmedCost, failure.UnconfirmedCost());
        assertFalse(failure.getMessage().contains("private-value"));
    }

    @Test
    @DisplayName("认证失败不会触发临时重试，也不暴露响应或访问密钥")
    void rejectsAuthenticationWithoutRetry() {
        status = 401;
        response = "private-value";
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> model.Chat(QUESTION, List.of()));
        assertEquals(IllegalStateException.class, failure.getClass());
        assertTrue(failure.getMessage().contains("401"));
        assertFalse(failure.getMessage().contains("private-value"));
        assertFalse(failure.getMessage().contains("test-only"));
    }

    @Test
    @DisplayName("已中断的请求保留线程中断标志，不触发模型重试")
    void preservesThreadInterruption() {
        response = "{}";
        Thread.currentThread().interrupt();
        try {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> model.Chat(QUESTION, List.of()));
            assertEquals(IllegalStateException.class, failure.getClass());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            // JUnit 会复用工作线程，清除本场景主动设置的中断标志。
            Thread.interrupted();
        }
    }

    /** 读取真实请求并按测试脚本返回响应，所有连接都限制在回环地址。 */
    private void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
