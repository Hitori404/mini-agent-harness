package com.xq.miniagent.model;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 使用真正的回环 HTTP 连接，首段被消费后服务端才放行尾段。 */
@DisplayName("模型增量协议")
class StreamingReplyTest {
    @Test
    @DisplayName("S04、S05 按调用索引拼接参数，整轮拒绝重复编号、不完整参数和截断")
    void checksEveryCallBeforeReturning() throws Exception {
        String response = """
                data: {"choices":[{"delta":{"content":"我查一下"}}]}

                data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"B","type":"function","function":{"name":"second","arguments":"{"}},{"index":0,"id":"A","type":"function","function":{"name":"first","arguments":"{}"}}]}}]}

                data: {"choices":[{"delta":{"tool_calls":[{"index":1,"function":{"arguments":"}"}}]},"finish_reason":"tool_calls"}]}

                data: [DONE]

                """;
        ModelReply reply = parse(response);
        assertEquals("我查一下", reply.message().content());
        assertEquals("first", reply.message().toolCalls().getFirst().name());
        assertEquals("{}", reply.message().toolCalls().getLast().argumentsJson());
        assertTrue(reply.estimated());
        assertThrows(RejectedModelReply.class, () -> parse(response.replace("\"B\"", "\"A\"")));
        assertThrows(RejectedModelReply.class, () -> parse(response.replace("\"}\"", "\"\"")));
        assertThrows(RejectedModelReply.class, () -> parse(response.replace("tool_calls\"}", "length\"}")));
        assertThrows(RejectedModelReply.class, () -> parse(response.replace("tool_calls\"}", "content_filter\"}")));
        assertThrows(TemporaryModelFailure.class, () -> parse(response.replace("data: [DONE]", "")));
    }

    private ModelReply parse(String response) throws Exception {
        ObjectMapper json = new ObjectMapper();
        StringBuilder preview = new StringBuilder();
        StreamingReply stream = new StreamingReply(json, preview::append);
        String decoded = stream.read(new ByteArrayInputStream(response.getBytes(StandardCharsets.UTF_8)));
        assertEquals("我查一下", preview.toString());
        return new ChatCompletionsCodec(json).decode("{}", decoded);
    }

    @Test
    @DisplayName("中文和表情逐字节到达，先收到首段，再收到结尾和独立用量")
    void readsBeforeEnd() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        CountDownLatch first = new CountDownLatch(1);
        AtomicBoolean observed = new AtomicBoolean();
        server.createContext("/", exchange -> {
            try (exchange; OutputStream out = exchange.getResponseBody()) {
                exchange.getRequestBody().readAllBytes();
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                String chunk = """
                        : comment
                        data: {"choices":[
                        data: {"index":0,"delta":{"content":"第一段😊","reasoning_content":"内部"}}]}

                        """;
                for (byte value : chunk.getBytes(StandardCharsets.UTF_8)) {
                    out.write(value);
                    out.flush();
                }
                try {
                    observed.set(first.await(3, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                out.write("""
                        data: {"choices":[{"delta":{"content":"结束"},"finish_reason":"stop"}]}

                        data: {"choices":[],"usage":{"prompt_tokens":17,"completion_tokens":3}}

                        data: [DONE]

                        """.getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
        try (OpenAiChatModel model = new OpenAiChatModel(new ObjectMapper(), url, "mock", "fake")) {
            StringBuilder visible = new StringBuilder();
            ModelReply reply = model.stream(List.of(ChatMessage.Text("user", "你好")), List.of(), text -> {
                if ("第一段😊".contentEquals(visible.append(text))) {
                    first.countDown();
                }
            });
            assertTrue(observed.get());
            assertEquals("第一段😊结束", visible.toString());
            assertEquals(visible.toString(), reply.message().content());
            assertEquals(17, reply.inputTokens());
            assertEquals(3, reply.outputTokens());
            assertFalse(reply.estimated());
        } finally {
            server.stop(0);
        }
    }
}
