package com.xq.miniagent.tool;

import com.xq.miniagent.mcp.McpClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;

/** 在每次任务内创建独立的工作区和 MCP 客户端。 */
@Component
public class ExampleRunResourceProvider implements RunResourceProvider {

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

    /** 确认 sessionId 是否已有文件目录。无法确认不存在时按已有目录保护。 */
    public boolean HasSessionDirectory(String sessionId) {
        return new Workspace(workspaceRoot, SessionKey(sessionId)).HasSessionDirectory();
    }

    /** 将区分大小写的 sessionId 转换为同一套目录名。 */
    private String SessionKey(String sessionId) {
        return HexFormat.of().formatHex(sessionId.getBytes(StandardCharsets.UTF_8));
    }

    /** 用 sessionId 确定文件目录，读取指定 skill 并返回本次任务的资源。 */
    @Override
    public RunResources Open(String sessionId, String skill) {
        String sessionKey = SessionKey(sessionId);
        Workspace workspace = new Workspace(workspaceRoot, sessionKey);
        McpClient mcpClient = new McpClient(mcpUrl, objectMapper);
        try {
            ToolArguments arguments = new ToolArguments(objectMapper);
            List<Tool> localTools = List.of(new CurrentTimeTool(arguments),
                    new ReadFileTool(arguments, workspace), new WriteFileTool(arguments, workspace));
            List<ToolDefinition> remoteTools = mcpClient.ListTools();
            String skillText = workspace.ReadSkill(skill);
            try {
                return McpResources.Bind(skillText, localTools, remoteTools, arguments, mcpClient);
            } catch (IllegalArgumentException exception) {
                // 此处目录来自远端，不能归为提交任务时的参数错误。
                throw new IllegalStateException("MCP 工具目录无效。", exception);
            }
        } catch (RuntimeException exception) {
            mcpClient.close();
            throw exception;
        }
    }
}
