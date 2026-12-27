package com.xq.miniagent.tool;

import com.xq.miniagent.mcp.McpClient;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 用技能正文 skillText、本地名 tools、远端定义 mcpTools、服务 mcpUrl 和转换器 mapper 限定任务资源。 */
public record ExecutorResources(String skillText, Set<String> tools, List<ToolDefinition> mcpTools,
                                String mcpUrl, ObjectMapper mapper) implements RunResourceProvider {

    /** 为 sessionId 提供本次获准的工具。恢复时 skill 为空，正文由已有检查点提供。 */
    @Override
    public RunResources Open(String sessionId, String skill) {
        if (!Set.of("current_time").containsAll(tools)) {
            throw new IllegalArgumentException("工具不可用。");
        }
        ToolArguments arguments = new ToolArguments(mapper);
        List<Tool> available = new ArrayList<>();
        if (tools.contains("current_time")) {
            available.add(new CurrentTimeTool(arguments));
        }
        if (!mcpTools.isEmpty() && (mcpUrl == null || mcpUrl.isBlank())) {
            throw new IllegalArgumentException("缺少本次任务的 MCP 服务地址。");
        }
        // 只绑定启动方交付的定义，不请求整个 MCP 目录。
        McpClient client = new McpClient(mcpTools.isEmpty() ? null : mcpUrl, mapper);
        return McpResources.Bind(skillText, available, mcpTools, arguments, client);
    }
}
