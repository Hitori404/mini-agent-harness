package com.xq.miniagent.tool;

import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 独立执行器只绑定启动方授予本次任务的资源，不读取宿主工作区。
 *
 * @param skillText 启动方提供的技能正文
 * @param tools 获准的本地工具名，空集合表示禁用
 * @param mcpTools 获准的远端工具定义，使用远端原名
 * @param mcpUrl 有远端工具时必填的服务地址
 * @param mapper 解析参数和 MCP 消息的 JSON 转换器
 */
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
        McpSession session = new McpSession(mcpTools.isEmpty() ? null : mcpUrl, mapper);
        return McpResources.bind(skillText, available, mcpTools, arguments, session);
    }
}
