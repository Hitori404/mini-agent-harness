package com.xq.miniagent.tool;

import com.xq.miniagent.sandbox.SandboxLease;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 一次任务的技能正文 skill、可用工具 tools 和负责远端调用与释放的 session。 */
record McpResources(String skill, List<Tool> tools, McpSession session, SandboxLease lease) implements RunResources {

    private static final int MAX_MODEL_NAME_LENGTH = 64;

    /**
     * 为 skillText 和 localTools 绑定本次获准的 remoteTools，不额外发现工具。
     * arguments 用于解析参数，session 仅按原名调用其所属端点的工具。
     */
    static McpResources bind(String skillText, List<Tool> localTools, List<ToolDefinition> remoteTools,
                             ToolArguments arguments, McpSession session) {
        validateRemoteTools(remoteTools, arguments);
        List<Tool> tools = new ArrayList<>(localTools);
        Set<String> names = new HashSet<>();
        // 本地工具保留自己的名称。
        for (Tool tool : localTools) {
            names.add(tool.Definition().name());
        }
        // 先校验完整目录，再按清单顺序为不同原名分配模型别名。
        for (ToolDefinition remote : remoteTools) {
            String name = modelName(remote.name(), names);
            names.add(name);
            ToolDefinition definition = new ToolDefinition(name, remote.description(), remote.parametersJson());
            tools.add(new McpTool(definition, remote.name(), session, arguments));
        }
        return new McpResources(skillText, List.copyOf(tools), session, null);
    }

    /** 同一端点每个原名必须唯一，不能用不同别名掩盖两个无法区分的恢复候选项。 */
    private static void validateRemoteTools(List<ToolDefinition> remoteTools, ToolArguments arguments) {
        Set<String> originals = new HashSet<>();
        for (ToolDefinition remote : remoteTools) {
            if (remote.name() == null || remote.name().isBlank() || !originals.add(remote.name())) {
                throw new IllegalArgumentException("远端工具原名缺失或重复。");
            }
            arguments.parse(remote.parametersJson());
        }
    }

    /** 将 remoteName 转换为最多 64 个字符且不与 names 冲突的模型函数名。 */
    private static String modelName(String remoteName, Set<String> names) {
        String base = "mcp_" + remoteName.replaceAll("[^A-Za-z0-9_-]", "_");
        String name = base.substring(0, Math.min(MAX_MODEL_NAME_LENGTH, base.length()));
        int index = 2;
        // 不同名称可能在替换字符或截断后重名，依次追加序号。
        while (names.contains(name)) {
            String suffix = "_" + index;
            name = base.substring(0, Math.min(MAX_MODEL_NAME_LENGTH - suffix.length(), base.length())) + suffix;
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
        try (lease) {
            session.close();
        }
    }
}
