package com.xq.miniagent.example.tool;

import com.xq.miniagent.core.RunResourceProvider;
import com.xq.miniagent.core.RunResources;
import com.xq.miniagent.core.tool.Tool;
import com.xq.miniagent.core.tool.ToolDefinition;
import com.xq.miniagent.example.mcp.McpClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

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

    /** 用 sessionId 确定文件目录，读取指定 skill 并返回本次任务的资源。 */
    @Override
    public RunResources Open(String sessionId, String skill) {
        String sessionKey = HexFormat.of().formatHex(sessionId.getBytes(StandardCharsets.UTF_8));
        Workspace workspace = new Workspace(workspaceRoot, sessionKey);
        McpClient mcpClient = new McpClient(mcpUrl, objectMapper);
        try {
            ToolArguments arguments = new ToolArguments(objectMapper);
            List<Tool> tools = new ArrayList<>();
            tools.add(new CurrentTimeTool(arguments));
            tools.add(new ReadFileTool(arguments, workspace));
            tools.add(new WriteFileTool(arguments, workspace));
            AddRemoteTools(tools, arguments, mcpClient);
            return new Resources(workspace.ReadSkill(skill), List.copyOf(tools), mcpClient);
        } catch (RuntimeException exception) {
            mcpClient.close();
            throw exception;
        }
    }

    /** 在 tools 中登记 mcpClient 发现的工具，让远端实现使用同一个参数解析器 arguments。 */
    private void AddRemoteTools(List<Tool> tools, ToolArguments arguments, McpClient mcpClient) {
        Set<String> names = new HashSet<>();
        // 本地名称优先，远程工具与已有名称冲突时追加序号。
        for (Tool tool : tools) {
            names.add(tool.Definition().name());
        }
        // 保留远端工具的原名，模型使用转换后的唯一名称。
        for (ObjectNode remote : mcpClient.ListTools()) {
            String remoteName = remote.get("name").stringValue();
            String name = ModelName(remoteName, names);
            names.add(name);
            ToolDefinition definition = new ToolDefinition(name, remote.path("description").stringValue(remoteName),
                    remote.get("inputSchema").toString());
            tools.add(new McpTool(definition, remoteName, mcpClient, arguments));
        }
    }

    /**
     * 将远端名称转换为最多 64 个字符的函数名。
     *
     * @param remoteName MCP 服务返回的原始名称
     * @param names 本次已经使用的名称
     * @return 注册表中唯一的模型函数名
     */
    private String ModelName(String remoteName, Set<String> names) {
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

    /** 一次任务持有的技能文本、可用工具和需要关闭的连接。 */
    private record Resources(String skill, List<Tool> tools, McpClient mcpClient) implements RunResources {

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
