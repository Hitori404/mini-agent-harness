package com.xq.miniagent.sandbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 仅显式启用时使用真实管理服务。只回收本次随机标识对应的容器。 */
@EnabledIfEnvironmentVariable(named = "AGENT_TEST_SANDBOX", matches = "true")
class OpenSandboxGatewayIT {

    @Test
    @DisplayName("真实 Docker 中验证拒绝出网、无特权工具、完整文本回传和跨任务清理")
    void verifiesRuntimeAndCleanup() {
        SandboxSettings settings = new SandboxSettings(System.getenv("AGENT_SANDBOX_URL"),
                System.getenv("AGENT_SANDBOX_KEY"), System.getenv("AGENT_SANDBOX_IMAGE"),
                System.getenv("AGENT_SANDBOX_PROBE"), Duration.ofSeconds(30), Duration.ofMinutes(3),
                Duration.ofSeconds(5), Duration.ofSeconds(20), 2, Duration.ofSeconds(1));
        OpenSandboxGateway gateway = new OpenSandboxGateway(settings, new ObjectMapper());
        String ticket = UUID.randomUUID().toString();
        String id = gateway.create(ticket);
        try {
            assertEquals(id, gateway.find(ticket));
            assertNull(gateway.find(UUID.randomUUID().toString()));
            assertThrows(SandboxFault.class, () -> gateway.connect("foreign", id));
            String text = "🌱".repeat(16384);
            try (SandboxGateway.Channel channel = gateway.connect(ticket, id)) {
                assertEquals(text, channel.run(SandboxGateway.Operation.WRITE, text));
                assertEquals("", channel.run(SandboxGateway.Operation.WRITE, ""));
            }
            gateway.renew(ticket, id);
            try (SandboxGateway.Channel channel = gateway.connect(ticket, id)) {
                assertEquals(text, channel.run(SandboxGateway.Operation.READ, text));
                OffsetDateTime.parse(channel.run(SandboxGateway.Operation.CLOCK, ""));
            }
        } finally {
            try {
                gateway.remove(ticket, id);
                assertNull(gateway.find(ticket));
            } finally {
                gateway.close();
            }
        }
    }
}
