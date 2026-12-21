package com.xq.miniagent.core.tool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 为一次任务建立按名称查找的工具表，保留登记顺序。 */
public final class ToolRegistry {

    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final List<ToolDefinition> definitions;

    /** 登记 availableTools，重名时阻止任务继续，防止同名工具互相覆盖。 */
    public ToolRegistry(List<Tool> availableTools) {
        List<ToolDefinition> registered = new ArrayList<>();
        // 使用同一份定义生成模型可见的列表和实际执行映射。
        for (Tool tool : availableTools) {
            ToolDefinition definition = tool.Definition();
            if (tools.putIfAbsent(definition.name(), tool) != null) {
                throw new IllegalStateException("本次任务存在重名工具。");
            }
            registered.add(definition);
        }
        definitions = List.copyOf(registered);
    }

    /** 返回可发给模型的有序定义列表。 */
    public List<ToolDefinition> Definitions() {
        return definitions;
    }

    /** 显示已登记的 name，移除换行等控制字符，避免把模型任意生成的名称写入日志。 */
    public String DisplayName(String name) {
        if (!tools.containsKey(name)) {
            return "未注册工具";
        }
        return name.replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", "_");
    }

    /** 按 toolCall 的名称执行工具，参数和工具执行错误转换为相同编号的失败结果。 */
    public ToolResult Execute(ToolCall toolCall) {
        Tool tool = tools.get(toolCall.name());
        if (tool == null) {
            return new ToolResult(toolCall.id(), false, "工具执行失败，工具未注册，请从本次工具列表中选择");
        }
        try {
            return new ToolResult(toolCall.id(), true, tool.Execute(toolCall.argumentsJson()));
        } catch (ToolFailure exception) {
            return new ToolResult(toolCall.id(), false, "工具执行失败，" + exception.getMessage());
        } catch (RuntimeException exception) {
            throw new RuntimeException("工具执行异常。", exception);
        }
    }
}
