package com.xq.miniagent.tool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 为一次任务建立按名称查找的工具表，保留登记顺序。 */
public final class ToolRegistry {

    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final List<ToolDefinition> definitions;
    private final java.util.Set<String> missing = new java.util.HashSet<>();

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
        return Execute(toolCall, null);
    }

    /** 保留本次执行中所有工具的身份和安全性声明。 */
    public Map<String, ToolIdentity> Identities() {
        Map<String, ToolIdentity> identities = new LinkedHashMap<>();
        // 按模型可见名称登记原始身份，后续调用复用该目录。
        for (Tool tool : tools.values()) {
            identities.put(tool.Definition().name(), tool.Identity());
        }
        return Map.copyOf(identities);
    }

    /** 在重放 toolCall 之前核对原始身份 original 和当前的幂等保证。 */
    public void CheckRetry(ToolCall toolCall, ToolIdentity original) {
        Tool current = tools.get(toolCall.name());
        if (current == null || original == null || !original.CanRetry() || !original.equals(current.Identity())) {
            throw new UnknownToolOutcome();
        }
    }

    /** 使用 context 和原始 toolCall 执行一次操作，仅将明确的失败交回模型。 */
    public ToolResult Execute(ToolCall toolCall, ToolExecutionContext context) {
        Tool tool = tools.get(toolCall.name());
        if (missing.contains(toolCall.name())) {
            throw new IllegalStateException("原工具不存在或参数定义已改变。");
        }
        if (tool == null) {
            return new ToolResult(toolCall.id(), false, "工具执行失败，工具未注册，请从本次工具列表中选择");
        }
        try {
            return new ToolResult(toolCall.id(), true, tool.Execute(toolCall.argumentsJson(), context));
        } catch (ToolFailure exception) {
            return new ToolResult(toolCall.id(), false, "工具执行失败，" + exception.getMessage());
        } catch (RuntimeException exception) {
            throw new UnknownToolOutcome();
        }
    }

    /** 以原目录 original 的名称重新绑定现有资源，禁止调用在原任务目录之外的工具。 */
    public void Restore(Map<String, ToolIdentity> original) {
        List<Tool> discovered = List.copyOf(tools.values());
        tools.clear();
        // 仅恢复能够唯一识别的操作。失效项要在实际使用时阻止执行。
        for (ToolIdentity identity : original.values()) {
            String alias = identity.definition().name();
            Tool matched = null;
            // 同一模型别名可能在重新发现后属于其他工具，必须检查服务端原名。
            for (Tool candidate : discovered) {
                if (candidate.Matches(identity)) {
                    if (matched != null) {
                        throw new IllegalStateException("原工具对应多个候选项。");
                    }
                    matched = candidate;
                }
            }
            if (matched == null) {
                missing.add(alias);
            } else {
                tools.put(alias, matched);
            }
        }
    }
}
