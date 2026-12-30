package com.xq.miniagent.tool;

import com.xq.miniagent.sandbox.SandboxLease;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 从 HTTP 任务的资源入口校验容器数据、文件发布边界和工具协议。 */
class SandboxToolsTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final SandboxLease lease = mock(SandboxLease.class);
    private final ToolExecutionContext attempt = new ToolExecutionContext("t", 1, "c", "op", 1);
    private final ToolCall read = new ToolCall("c", "read_file", "{\"path\":\"plan.md\"}");
    private ExampleRunResourceProvider provider;
    private Path file;

    @BeforeEach
    void prepare(@TempDir Path directory) throws IOException {
        Path root = directory.toRealPath();
        provider = new ExampleRunResourceProvider(root, "", mapper);
        file = root.resolve("sessions/41/plan.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "旧版本");
    }

    @Test
    @DisplayName("64 KiB UTF-8 边界经沙箱往返，沿用直接调用的定义和重试安全性")
    void roundTripsConfirmedVersion() throws IOException {
        String text = "🌱".repeat(16 * 1024);
        String time = OffsetDateTime.now().toString();
        when(lease.write(text)).thenReturn(text);
        when(lease.read(text)).thenReturn(text);
        when(lease.currentTime()).thenReturn(time);
        doAnswer(call -> {
            assertEquals("旧版本", Files.readString(file));
            call.getArgument(2, Runnable.class).run();
            return null;
        }).when(lease).commit(eq(attempt), any(), any());
        try (RunResources resources = provider.openSandbox("A", null, lease);
             RunResources local = provider.Open("A", null)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            assertEquals(new ToolRegistry(local.Tools()).Identities(), tools.Identities());
            assertTrue(tools.Execute(write(text), attempt).success());
            assertEquals(text, Files.readString(file));
            assertEquals(text, tools.Execute(read, attempt).content());
            assertEquals(time, tools.Execute(new ToolCall("c", "current_time", "{}"), attempt).content());
        }
    }

    @Test
    @DisplayName("越界、类型错误、额外实例号、无效编码及超限内容在发往沙箱前被拒绝")
    void rejectsInvalidInputsBeforeDispatch() throws IOException {
        try (RunResources resources = provider.openSandbox("A", null, lease)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            for (String json : List.of("{}", "{\"path\":1}", "{\"path\":\"../plan.md\"}",
                    "{\"path\":\"/etc/passwd\"}", "{\"path\":\"plan.md\",\"sandboxId\":\"x\"}")) {
                assertFalse(tools.Execute(new ToolCall("c", "read_file", json), attempt).success());
            }
            assertFalse(tools.Execute(write("x".repeat(65537)), attempt).success());
            assertFalse(tools.Execute(write("\uD800"), attempt).success());
            assertFalse(tools.Execute(new ToolCall("c", "current_time", "{\"sandboxId\":1}"), attempt).success());
            assertEquals("旧版本", Files.readString(file));
            Files.write(file, new byte[]{(byte) 0xff});
            assertFalse(tools.Execute(read, attempt).success());
            verifyNoInteractions(lease);
        }
    }

    @Test
    @DisplayName("沙箱篡改、保存前中断和已失效的尝试都不能发布草稿")
    void rejectsLateWrites() throws IOException {
        when(lease.write("新版本")).thenReturn("其他版本", "新版本");
        doThrow(new UnknownToolOutcome()).when(lease).commit(eq(attempt), any(), any());
        try (RunResources resources = provider.openSandbox("A", null, lease)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            assertThrows(UnknownToolOutcome.class, () -> tools.Execute(write("新版本"), attempt));
            assertThrows(UnknownToolOutcome.class, () -> tools.Execute(write("新版本"), attempt));
            assertEquals("旧版本", Files.readString(file));
            try (java.util.stream.Stream<Path> files = Files.list(file.getParent())) {
                assertEquals(List.of(file), files.toList());
            }
        }
    }

    private ToolCall write(String text) {
        return new ToolCall("c", "write_file", mapper.createObjectNode()
                .put("path", "plan.md").put("content", text).toString());
    }
}
