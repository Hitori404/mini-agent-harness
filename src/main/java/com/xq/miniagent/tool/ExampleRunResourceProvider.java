package com.xq.miniagent.tool;

import com.xq.miniagent.sandbox.SandboxLease;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/** 在每次任务内创建独立的工作区和 MCP 客户端。 */
@Component
public class ExampleRunResourceProvider implements RunResourceProvider, SessionDirectory {

    private final Path workspaceRoot;
    private final String mcpUrl;
    private final ObjectMapper objectMapper;

    /** 保存工作区根目录 workspaceRoot、可选的 mcpUrl 和 JSON 解析器 objectMapper。 */
    public ExampleRunResourceProvider(@Value("${agent.workspace}") Path workspaceRoot,
                                      @Value("${agent.mcp-url}") String mcpUrl, ObjectMapper objectMapper) {
        this.workspaceRoot = workspaceRoot;
        this.mcpUrl = mcpUrl;
        this.objectMapper = objectMapper;
    }

    /** 仅列出符合实际加载规则的技能名称。没有技能目录时返回空列表，不创建会话或打开 MCP。 */
    public List<String> listSkills() {
        Path root = workspaceRoot.toAbsolutePath().normalize().resolve("skills");
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(root)) {
            Workspace workspace = workspaceFor("skills");
            return entries.map(path -> path.getFileName().toString())
                    .filter(name -> isAvailable(workspace, name)).sorted().toList();
        } catch (IOException failure) {
            throw new IllegalStateException("无法读取技能目录。", failure);
        }
    }

    private boolean isAvailable(Workspace workspace, String name) {
        try {
            workspace.readSkill(name);
            return !name.isBlank();
        } catch (IllegalArgumentException invalid) {
            // 不可用的单个技能不能影响其他技能，也不能向浏览器泄露文件名和实际路径。
            return false;
        }
    }

    /** {@inheritDoc} */
    @Override
    public boolean hasSessionDirectory(String sessionId) {
        return HasSessionDirectory(sessionId);
    }

    /** 兼容已有 Java 调用方及其覆写，无法确认目录不存在时按已有目录保护。 */
    public boolean HasSessionDirectory(String sessionId) {
        return workspaceFor(sessionId).hasSessionDirectory();
    }

    /** 探测目录和实际读写共用 UTF-8 十六进制映射，在大小写不敏感的文件系统上也能区分会话。 */
    private Workspace workspaceFor(String sessionId) {
        String sessionKey = HexFormat.of().formatHex(sessionId.getBytes(StandardCharsets.UTF_8));
        return new Workspace(workspaceRoot, sessionKey);
    }

    /** 只读生成原文和拟写入内容，复用实际工具的参数和工作区校验，失败时不创建文件。 */
    public WritePreview previewWrite(String sessionId, String argumentsJson) {
        Workspace workspace = workspaceFor(sessionId);
        WriteFileTool tool = new WriteFileTool(new ToolArguments(objectMapper), workspace);
        ObjectNode arguments = tool.validate(argumentsJson);
        String path = arguments.get("path").stringValue();
        String content = arguments.get("content").stringValue();
        workspace.validateWrite(path, content);
        return new WritePreview(path, workspace.readOriginal(path), content);
    }

    /** 会话内相对路径 path、可为空的原文 original 和完整新内容 content，仅读取时使用。 */
    public record WritePreview(String path, String original, String content) {
    }

    /** 用 sessionId 确定文件目录，读取指定 skill 并返回本次任务的资源。 */
    @Override
    public RunResources Open(String sessionId, String skill) {
        return openResources(sessionId, skill, null);
    }

    /** 仅供已领取的 HTTP 任务使用，接管经核验的本次沙箱，打开失败时立即释放。 */
    public RunResources openSandbox(String sessionId, String skill, SandboxLease lease) {
        java.util.Objects.requireNonNull(lease);
        try {
            return openResources(sessionId, skill, lease);
        } catch (RuntimeException failure) {
            lease.close();
            throw failure;
        }
    }

    private RunResources openResources(String sessionId, String skill, SandboxLease lease) {
        Workspace workspace = workspaceFor(sessionId);
        McpSession mcpSession = new McpSession(mcpUrl, objectMapper);
        try {
            ToolArguments arguments = new ToolArguments(objectMapper);
            List<LocalTool> definitions = List.of(new CurrentTimeTool(arguments),
                    new ReadFileTool(arguments, workspace), new WriteFileTool(arguments, workspace));
            List<Tool> localTools = definitions.stream()
                    .<Tool>map(tool -> lease == null ? tool : new SandboxTool(tool, workspace, lease)).toList();
            List<ToolDefinition> remoteTools = mcpSession.listTools();
            String skillText = workspace.readSkill(skill);
            try {
                McpResources result = McpResources.bind(skillText, localTools, remoteTools, arguments, mcpSession);
                return lease == null ? result : new McpResources(result.skill(), result.tools(), mcpSession, lease);
            } catch (IllegalArgumentException exception) {
                // 此处目录来自远端，不能归为提交任务时的参数错误。
                throw new IllegalStateException("MCP 工具目录无效。", exception);
            }
        } catch (RuntimeException exception) {
            mcpSession.close();
            throw exception;
        }
    }
}
