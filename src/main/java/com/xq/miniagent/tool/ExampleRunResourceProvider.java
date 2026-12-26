package com.xq.miniagent.tool;

import com.xq.miniagent.mcp.McpClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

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
        Path directory = workspaceRoot.resolve("sessions").resolve(SessionKey(sessionId));
        return !java.nio.file.Files.notExists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS);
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
            List<Tool> tools = new ArrayList<>();
            tools.add(new CurrentTimeTool(arguments));
            tools.add(new ReadFileTool(arguments, workspace));
            tools.add(new WriteFileTool(arguments, workspace));
            AddRemoteTools(tools, arguments, mcpClient, null);
            return new Resources(workspace.ReadSkill(skill), List.copyOf(tools), mcpClient);
        } catch (RuntimeException exception) {
            mcpClient.close();
            throw exception;
        }
    }

    /** 用 arguments 将 mcpClient 发现的工具登记到 tools，只接受 allowed 指定的原名。应用模式传 null。 */
    static void AddRemoteTools(List<Tool> tools, ToolArguments arguments, McpClient mcpClient, Set<String> allowed) {
        Set<String> names = new HashSet<>();
        Set<String> found = new HashSet<>();
        // 本地名称优先，远程工具与已有名称冲突时追加序号。
        for (Tool tool : tools) {
            names.add(tool.Definition().name());
        }
        // 保留远端工具的原名，模型使用转换后的唯一名称。
        for (ToolDefinition remote : mcpClient.ListTools()) {
            String remoteName = remote.name();
            if (allowed != null && !allowed.contains(remoteName)) {
                continue;
            }
            if (allowed != null && !found.add(remoteName)) {
                throw new IllegalStateException("远端工具原名重复。");
            }
            String name = ModelName(remoteName, names);
            names.add(name);
            ToolDefinition definition = new ToolDefinition(name, remote.description(), remote.parametersJson());
            tools.add(new McpTool(definition, remoteName, mcpClient, arguments));
        }
        if (allowed != null && !found.containsAll(allowed)) {
            throw new IllegalStateException("缺少指定的远端工具。");
        }
    }

    /**
     * 将远端名称转换为最多 64 个字符的函数名。
     *
     * @param remoteName MCP 服务返回的原始名称
     * @param names 本次已经使用的名称
     * @return 注册表中唯一的模型函数名
     */
    private static String ModelName(String remoteName, Set<String> names) {
        String base = "mcp_" + remoteName.replaceAll("[^A-Za-z0-9_-]", "_");
        String name = base.substring(0, Math.min(64, base.length()));
        int index = 2;
        // 不同名称可能在替换字符或截断后重名，依次追加序号。
        while (names.contains(name)) {
            String suffix = "_" + index;
            name = base.substring(0, Math.min(64 - suffix.length(), base.length())) + suffix;
            index++;
        }
        return name;
    }

    /**
     * 一次任务持有的资源。
     * @param skill 技能正文
     * @param tools 已绑定本次会话的工具列表
     * @param mcpClient 任务结束时需要关闭的远端客户端
     */
    record Resources(String skill, List<Tool> tools, McpClient mcpClient) implements RunResources {

        /** 返回任务指定的技能文本。 */
        @Override
        public String SkillText() {
            return skill;
        }

        /** 返回已绑定当前会话的工具。 */
        @Override
        public List<Tool> Tools() {
            return tools;
        }

        /** 释放已建立的远端会话。 */
        @Override
        public void close() {
            mcpClient.close();
        }
    }
}
