package com.xq.miniagent.tool;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 通过实际登记的文件工具验证会话隔离、参数检查和 UTF-8 字节上限。 */
class WorkspaceTest {

    private static final String SESSION_ID = "A";
    private final ObjectMapper mapper = new ObjectMapper();

    @TempDir
    Path root;
    private ExampleRunResourceProvider provider;

    @Test
    @DisplayName("列举与搜索仅访问本会话，局部替换必须唯一且遵守最终文件字节数")
    void editsOnlyUniqueText() {
        Workspace files = new Workspace(root, "one");
        new Workspace(root, "two").writeFile("plan.md", "其他会话");
        files.writeFile("plan.md", "周一\n周二\n周二");
        assertEquals(1, files.find("").size());
        assertEquals(List.of(2, 3), files.find("周二").stream().map(Workspace.Match::line).toList());
        assertEquals("周三\n周二\n周二", files.edited("plan.md", "周一", "周三"));
        assertThrows(ToolFailure.class, () -> files.edited("plan.md", "周二", "周四"));
        assertThrows(ToolFailure.class, () -> files.edited("plan.md", "周五", "周四"));
        assertThrows(ToolFailure.class, () -> files.edited("plan.md", "周一", "x".repeat(65_536)));
        assertThrows(ToolFailure.class, () -> files.edited("../plan.md", "周一", "周二"));
        assertEquals("周一\n周二\n周二", files.readFile("plan.md"));
    }

    @BeforeEach
    void setUp() throws IOException {
        root = root.toRealPath();
        provider = new ExampleRunResourceProvider(root, "", mapper);
    }

    @Test
    @DisplayName("超限写入不覆盖原文件，合法替换后不遗留临时文件，同名文件按会话隔离")
    void preservesFileWhenWriteExceedsLimit() throws IOException {
        String exactLimit = "🌱".repeat(16 * 1024);
        SessionDirectory directories = provider;
        try (RunResources first = provider.Open(SESSION_ID, null);
             RunResources second = provider.Open("a", null)) {
            ToolRegistry tools = new ToolRegistry(first.Tools());
            ToolRegistry other = new ToolRegistry(second.Tools());

            assertFalse(directories.hasSessionDirectory(SESSION_ID));
            assertTrue(tools.Execute(write("笔记\\第一页.txt", exactLimit)).success());
            assertTrue(provider.HasSessionDirectory(SESSION_ID));
            assertTrue(directories.hasSessionDirectory(SESSION_ID));
            assertFalse(directories.hasSessionDirectory("a"));
            ToolCall read = new ToolCall("read", "read_file", "{\"path\":\"笔记/第一页.txt\"}");
            assertFalse(other.Execute(read).success());
            assertFalse(tools.Execute(write("笔记/第一页.txt", exactLimit + "x")).success());
            assertEquals(new ToolResult("read", true, exactLimit), tools.Execute(read));
            assertTrue(tools.Execute(write("笔记/第一页.txt", "")).success());
            assertEquals(new ToolResult("read", true, ""), tools.Execute(read));
        }
        try (Stream<Path> files = Files.list(root.resolve("sessions/41/笔记"))) {
            assertEquals(List.of("第一页.txt"), files.map(path -> path.getFileName().toString()).toList());
        }
    }

    @Test
    @DisplayName("非法路径和异常 JSON 均按原调用编号返回失败，校验期间不创建会话目录")
    void rejectsInvalidWritesBeforeCreatingDirectories() {
        try (RunResources resources = provider.Open(SESSION_ID, null)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            for (String path : List.of("", "../文件", "目录\\..\\文件", "/绝对路径", "C:/文件", "dir//a",
                    "con.txt", "NUL", "a.", "目录/a ", "a:b")) {
                assertRejected(tools.Execute(write(path, "拒绝写入")));
            }
            for (String json : List.of(" ", "null", "[]", "{}", "{\"path\":\"a\",\"content\":1}",
                    "{\"path\":\"a\",\"content\":\"b\",\"extra\":true}",
                    "{\"path\":\"a\",\"path\":\"b\",\"content\":\"c\"}",
                    "{\"path\":\"a\",\"content\":\"b\"} {}")) {
                assertRejected(tools.Execute(new ToolCall("write", "write_file", json)));
            }
            assertFalse(provider.HasSessionDirectory(SESSION_ID));
        }
    }

    @Test
    @DisplayName("共享技能按 UTF-8 字节数校验，越界目录、超长正文和无效编码均阻止任务开始")
    void validatesSkillNameLengthAndEncoding() throws IOException {
        Path skill = Files.createDirectories(root.resolve("skills/说明")).resolve("SKILL.md");
        String exactLimit = "🌱".repeat(4 * 1024);
        Files.writeString(skill, exactLimit);
        try (RunResources resources = provider.Open(SESSION_ID, "说明")) {
            assertEquals(exactLimit, resources.SkillText());
        }
        assertThrows(IllegalArgumentException.class, () -> provider.Open(SESSION_ID, "../说明"));
        Files.writeString(skill, exactLimit + "x");
        assertThrows(IllegalArgumentException.class, () -> provider.Open(SESSION_ID, "说明"));
        Files.write(skill, new byte[]{(byte) 0xff});
        assertThrows(IllegalArgumentException.class, () -> provider.Open(SESSION_ID, "说明"));
    }

    @Test
    @DisplayName("拒绝把目录当作普通文件，读取超长或编码错误的文件不返回部分内容")
    void rejectsDirectoriesOversizedAndInvalidFiles() throws IOException {
        Path directory = Files.createDirectories(root.resolve("sessions/41/notes"));
        Path file = directory.resolve("a.txt");
        ToolCall read = new ToolCall("read", "read_file", "{\"path\":\"notes/a.txt\"}");
        try (RunResources resources = provider.Open(SESSION_ID, null)) {
            ToolRegistry tools = new ToolRegistry(resources.Tools());
            assertRejected(tools.Execute(write("notes", "不能替换目录")));
            assertTrue(Files.isDirectory(directory));
            Files.writeString(file, "private-content" + "a".repeat(64 * 1024));
            ToolResult tooLarge = tools.Execute(read);
            assertFalse(tooLarge.success());
            assertFalse(tooLarge.content().contains("private-content"));
            Files.write(file, new byte[]{(byte) 0xff});
            ToolResult invalid = tools.Execute(read);
            assertFalse(invalid.success());
            assertFalse(invalid.content().contains(root.toString()));
        }
    }

    private ToolCall write(String path, String content) {
        String arguments = mapper.createObjectNode().put("path", path).put("content", content).toString();
        return new ToolCall("write", "write_file", arguments);
    }

    private void assertRejected(ToolResult result) {
        assertEquals("write", result.callId());
        assertFalse(result.success());
        assertFalse(result.content().contains(root.toString()));
    }
}
