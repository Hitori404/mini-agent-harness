package com.xq.miniagent.sandbox;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 本机管理服务替身，验证创建协议、失败分类和配置边界，无需数据库或 Docker。 */
class OpenSandboxGatewayTest {
    private static final String PROBE = "192.0.2.1:9090";
    private static final String KEY = "test-management-secret";
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger count = new AtomicInteger();
    private HttpServer server;
    private OpenSandboxGateway gateway;
    private volatile int status = 202;
    private volatile String response = "{\"id\":\"instance\"}";
    private volatile JsonNode request;
    private volatile String instance;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/sandboxes", exchange -> {
            try (exchange) {
                count.incrementAndGet();
                if ("POST".equals(exchange.getRequestMethod())) {
                    request = mapper.readTree(exchange.getRequestBody());
                }
                String body = instance != null && exchange.getRequestURI().getPath().endsWith("/instance")
                        ? instance : response;
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        gateway = new OpenSandboxGateway(settings("http://127.0.0.1:" + server.getAddress().getPort(), PROBE), mapper);
    }

    @AfterEach
    void stop() {
        gateway.close();
        server.stop(0);
    }

    private SandboxSettings settings(String url, String probe) {
        return new SandboxSettings(url, KEY, "trusted-image", probe, Duration.ofMinutes(30), Duration.ofHours(1),
                Duration.ofMinutes(5), Duration.ofSeconds(5), 2, Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("仅发送一次拒绝出网的创建请求，管理密钥和宿主资源不进入请求体")
    void restrictsCreation() {
        assertEquals("instance", gateway.create("reservation"));
        assertEquals(1, count.get());
        assertEquals("deny", request.at("/networkPolicy/defaultAction").stringValue());
        assertEquals("[]", request.at("/networkPolicy/egress").toString());
        assertEquals("reservation", request.at("/metadata/mini-agent-ticket").stringValue());
        assertEquals(3600, request.path("timeout").intValue());
        assertFalse(request.has("volumes"));
        assertFalse(request.has("env"));
        assertFalse(request.toString().contains(KEY));
    }

    @Test
    @DisplayName("创建响应截断、空值、超时或服务器错误都保留原预留，不自动重发")
    void keepsUncertainReservation() {
        for (String reply : List.of("{", "null", "{}", "{\"id\":\"../untrusted\"}")) {
            response = reply;
            assertCreateFault(SandboxFault.Kind.UNCERTAIN);
        }
        status = 408;
        assertCreateFault(SandboxFault.Kind.UNCERTAIN);
        status = 503;
        assertCreateFault(SandboxFault.Kind.UNCERTAIN);
        status = 429;
        assertCreateFault(SandboxFault.Kind.UNAVAILABLE);
        status = 403;
        assertCreateFault(SandboxFault.Kind.REJECTED);
        assertEquals(8, count.get());
    }

    private void assertCreateFault(SandboxFault.Kind expected) {
        SandboxFault failure = assertThrows(SandboxFault.class, () -> gateway.create("reservation"));
        assertEquals(expected, failure.kind());
    }

    @Test
    @DisplayName("管理服务路由返回的普通 404 不能当作已停用的证据")
    void rejectsUnrelatedNotFound() {
        status = 404;
        response = "{\"message\":\"route not found\"}";
        SandboxFault failure = assertThrows(SandboxFault.class, () -> gateway.remove("reservation", "instance"));
        assertEquals(SandboxFault.Kind.UNAVAILABLE, failure.kind());
    }

    @Test
    @DisplayName("已有实例仅使用 DNS 过滤时即使策略显示全部拒绝也禁止连接数据面")
    void rejectsDnsOnlyEnforcement() {
        status = 200;
        instance = """
                {"id":"instance","image":{"uri":"trusted-image"},"metadata":{"mini-agent-ticket":"reservation"},
                 "entrypoint":["sleep","infinity"],"status":{"state":"Running","reason":"ready","message":"ready",
                 "lastTransitionAt":"2026-01-01T00:00:00Z"},"createdAt":"2026-01-01T00:00:00Z",
                 "expiresAt":"2099-01-01T00:00:00Z"}
                """;
        response = """
                {"status":"ok","mode":"deny_all","enforcementMode":"dns","policy":{"defaultAction":"deny","egress":[]}}
                """;
        SandboxFault failure = assertThrows(SandboxFault.class, () -> gateway.connect("reservation", "instance"));
        assertEquals(SandboxFault.Kind.REJECTED, failure.kind());
        assertEquals(2, count.get());
    }

    @Test
    @DisplayName("拒绝远端明文、地址中的凭据及不能作为出网对照的探测目标")
    void rejectsUnsafeConfiguration() {
        for (String url : List.of("http://192.0.2.1", "https://a:b@example.com", "https://host/path", "bad url")) {
            assertThrows(SandboxFault.class, () -> settings(url, PROBE).endpoint());
        }
        for (String probe : List.of("0.0.0.0:1", "127.0.0.1:80", "256.1.2.3:1234", "192.0.2.1:65536")) {
            assertThrows(SandboxFault.class, () -> settings("https://example.com", probe).endpoint());
        }
        assertFalse(settings("https://example.com", PROBE).toString().contains(KEY));
    }
}
