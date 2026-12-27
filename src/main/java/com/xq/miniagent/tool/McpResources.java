package com.xq.miniagent.tool;

import com.xq.miniagent.mcp.McpClient;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 一次任务的技能正文 skill、可用工具 tools 和负责远端调用与会话释放的 mcpClient。 */
record McpResources(String skill, List<Tool> tools, McpClient mcpClient) implements RunResources {

    /**
     * 为 skillText 和 localTools 绑定本次获准的 remoteTools，不额外发现工具。
     * arguments 用于解析参数，mcpClient 仅按原名调用其所属端点的工具。
     */
    static McpResources Bind(String skillText, List<Tool> localTools, List<ToolDefinition> remoteTools,
                             ToolArguments arguments, McpClient mcpClient) {
        Set<String> originals = new HashSet<>();
        // 同一端点的原名必须唯一，重复项不能靠给模型别名追加序号来区分。
        for (ToolDefinition remote : remoteTools) {
            if (remote.name() == null || remote.name().isBlank() || !originals.add(remote.name())) {
                throw new IllegalArgumentException("远端工具原名缺失或重复。");
            }
            arguments.Parse(remote.parametersJson());
        }

        List<Tool> tools = new ArrayList<>(localTools);
        Set<String> names = new HashSet<>();
        // 本地工具保留自己的名称。
        for (Tool tool : localTools) {
            names.add(tool.Definition().name());
        }
        // 先校验完整目录，再按清单顺序为不同原名分配模型别名。
        for (ToolDefinition remote : remoteTools) {
            String name = ModelName(remote.name(), names);
            names.add(name);
            ToolDefinition definition = new ToolDefinition(name, remote.description(), remote.parametersJson());
            tools.add(new McpTool(definition, remote.name(), mcpClient, arguments));
        }
        return new McpResources(skillText, List.copyOf(tools), mcpClient);
    }

    /** 将 remoteName 转换为最多 64 个字符且不与 names 冲突的模型函数名。 */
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

    /** 返回本次任务的技能正文。 */
    @Override
    public String SkillText() {
        return skill;
    }

    /** 返回本次任务已绑定的本地和远端工具。 */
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
