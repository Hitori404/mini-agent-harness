package com.xq.miniagent.tool;

import com.xq.miniagent.agent.MessageOptions;
import com.xq.miniagent.sandbox.SandboxLease;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/** 在每次任务内创建独立的工作区和 MCP 客户端。 */
@Component
public class ExampleRunResourceProvider implements RunResourceProvider, SessionDirectory {

    private final Path workspaceRoot;
    private final String mcpUrl;
    private final ObjectMapper objectMapper;

    private final MessageTools messageTools;

    /** 仅工作台任务使用按消息授权的工具目录。 */
    @Autowired
    public ExampleRunResourceProvider(@Value("${agent.workspace}") Path workspaceRoot,
                                      @Value("${agent.mcp-url}") String mcpUrl, ObjectMapper objectMapper,
                                      MessageTools messageTools) {
        this.workspaceRoot = workspaceRoot;
        this.mcpUrl = mcpUrl;
        this.objectMapper = objectMapper;
        this.messageTools = messageTools;
    }

    /** 保存工作区根目录 workspaceRoot、可选的 mcpUrl 和 JSON 解析器 objectMapper。 */
    public ExampleRunResourceProvider(Path workspaceRoot, String mcpUrl, ObjectMapper objectMapper) {
        this(workspaceRoot, mcpUrl, objectMapper, null);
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
        return previewWrite(sessionId, "write_file", argumentsJson);
    }

    /** 计算整文件和局部编辑的完整审批版本，拒绝歧义。 */
    public WritePreview previewWrite(String sessionId, String name, String argumentsJson) {
        Workspace workspace = workspaceFor(sessionId);
        ToolArguments parser = new ToolArguments(objectMapper);
        if ("edit_file".equals(name)) {
            WorkspaceTool edit = editor(parser, workspace);
            ObjectNode fields = edit.validate(argumentsJson);
            String path = fields.get("path").stringValue();
            String original = workspace.readFile(path);
            String content = edit.executeValidated(fields);
            if (!original.equals(workspace.readFile(path))) {
                throw new ToolFailure("审阅期间文件已变化");
            }
            return new WritePreview(path, original, content);
        }
        WriteFileTool tool = new WriteFileTool(parser, workspace);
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
    /** 按会话列出安全文本或匹配行。 */
    public List<FileHit> find(String sessionId, String query) {
        return workspaceFor(sessionId).find(query).stream()
                .map(hit -> new FileHit(hit.path(), hit.line(), hit.excerpt())).toList();
    }

    /** 返回已检查的会话相对路径的 UTF-8 正文。 */
    public String text(String sessionId, String path) {
        return workspaceFor(sessionId).readFile(path);
    }

    /** 相对路径、命中行号（列表为零）和上下文。 */
    public record FileHit(String path, int line, String excerpt) {
    }

    private WorkspaceTool editor(ToolArguments arguments, Workspace workspace) {
        return new WorkspaceTool(arguments, objectMapper, workspace, "edit_file", "替换仅出现一次的原文",
                "path", "target", "replacement");
    }

    @Override
    public RunResources Open(String sessionId, String skill) {
        return openResources(sessionId, skill, null, null);
    }

    /** 仅供已领取的 HTTP 任务使用，接管经核验的本次沙箱，打开失败时立即释放。 */
    public RunResources openSandbox(String sessionId, String skill, SandboxLease lease) {
        return openSandbox(sessionId, skill, lease, null);
    }

    /** 仅新协议按选择加载额外文本工具。未选启动服务时不连接 MCP。 */
    public RunResources openSandbox(String sessionId, String skill, SandboxLease lease,
                                    MessageOptions options) {
        Objects.requireNonNull(lease);
        try {
            return openResources(sessionId, skill, lease, options);
        } catch (RuntimeException failure) {
            lease.close();
            throw failure;
        }
    }

    private RunResources openResources(String sessionId, String skill, SandboxLease lease,
                                       MessageOptions options) {
        Workspace workspace = workspaceFor(sessionId);
        McpSession mcpSession = new McpSession(options == null
                ? mcpUrl : "", objectMapper);
        try {
            ToolArguments arguments = new ToolArguments(objectMapper);
            List<LocalTool> definitions = new ArrayList<>(List.of(new CurrentTimeTool(arguments),
                    new ReadFileTool(arguments, workspace), new WriteFileTool(arguments, workspace)));
            if (options != null) {
                definitions.add(new WorkspaceTool(arguments, objectMapper, workspace, "list_files", "列出会话文本"));
                definitions.add(new WorkspaceTool(arguments, objectMapper, workspace, "search_files", "搜索会话文本", "query"));
                definitions.add(editor(arguments, workspace));
            }
            List<Tool> localTools = definitions.stream()
                    .<Tool>map(tool -> lease == null ? tool : new SandboxTool(tool, workspace, lease)).toList();
            if (options != null && messageTools != null) {
                String skillText = workspace.readSkill(skill);
                mcpSession.close();
                return messageTools.open(sessionId, skillText, localTools, options, lease, arguments);
            }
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
