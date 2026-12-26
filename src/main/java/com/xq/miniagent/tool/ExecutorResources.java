package com.xq.miniagent.tool;

import com.xq.miniagent.mcp.McpClient;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 用技能正文 skillText、本地名 tools、远端原名 mcpTools、服务 mcpUrl 和转换器 mapper 限定任务资源。 */
public record ExecutorResources(String skillText, Set<String> tools, Set<String> mcpTools,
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
        McpClient client = new McpClient(mcpTools.isEmpty() ? null : mcpUrl, mapper);
        try {
            ExampleRunResourceProvider.AddRemoteTools(available, arguments, client, mcpTools);
            return new ExampleRunResourceProvider.Resources(skillText, List.copyOf(available), client);
        } catch (RuntimeException failure) {
            client.close();
            throw failure;
        }
    }
}
