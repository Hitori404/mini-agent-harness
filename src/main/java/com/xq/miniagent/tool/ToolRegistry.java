package com.xq.miniagent.tool;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 为一次任务建立按名称查找的工具表，保留登记顺序。 */
public final class ToolRegistry {

    private final Map<String, Tool> tools = new LinkedHashMap<>();
    private final List<ToolDefinition> definitions;
    private final Set<String> missing = new HashSet<>();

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

    /** 核对实际恢复到原别名的工具，目录缺失或用途变化时拒绝沿用批准。 */
    public boolean matchesApproval(ToolIdentity identity) {
        Tool tool = tools.get(identity.definition().name());
        return tool != null && tool.Matches(identity)
                && tool.Definition().description().equals(identity.definition().description());
    }

    /** 将审阅的原文绑定到本次沙箱写入，null 只授权新建。仅在登记前调用。 */
    public void guardWrite(String original) {
        guardWrite("write_file", original);
    }

    /** 按实际工具名安装本次原文条件。 */
    public void guardWrite(String name, String original) {
        if (!(tools.get(name) instanceof SandboxTool tool)) {
            throw new IllegalStateException("文件写入缺少会话沙箱。");
        }
        tools.put(name, new SandboxTool(tool.original(), tool.workspace(), tool.lease(),
                Optional.ofNullable(original)));
    }

    /** 不提供执行上下文，错误分类与 {@link #Execute(ToolCall, ToolExecutionContext)} 相同。 */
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

    /**
     * 在重放 toolCall 之前核对原始身份 original 和当前的幂等保证。
     *
     * @throws UnknownToolOutcome 原工具已失效、不具备重试保证或当前身份与记录不一致
     */
    public void CheckRetry(ToolCall toolCall, ToolIdentity original) {
        Tool current = tools.get(toolCall.name());
        if (current == null || original == null || !original.CanRetry() || !original.equals(current.Identity())) {
            throw new UnknownToolOutcome();
        }
    }

    /**
     * 在本次任务的可见范围内执行一次操作。
     *
     * @param toolCall 具有模型调用编号、登记名称和参数的调用
     * @param context 执行位置及幂等标识，直接调用可为空
     * @return 与原调用编号配对的结果，未登记工具和明确的工具错误以失败结果返回
     * @throws IllegalStateException 恢复时找不到原工具或其定义已改变
     * @throws UnknownToolOutcome 未能确认执行结果，禁止把底层异常或未确认的结果反馈给模型
     */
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

    /**
     * 以检查点原目录 original 的别名绑定本次可用资源，移除原目录以外的工具。
     * 对暂时缺失的工具只保留失效标记，恢复时不重放已经完成的调用。
     *
     * @throws IllegalStateException 同一原始身份有多个候选项，无法确定应执行哪一项
     */
    public void Restore(Map<String, ToolIdentity> original) {
        List<Tool> discovered = List.copyOf(tools.values());
        tools.clear();
        // 仅恢复能够唯一识别的操作。失效项要在实际使用时阻止执行。
        for (ToolIdentity identity : original.values()) {
            String alias = identity.definition().name();
            Tool matched = findUniqueMatch(discovered, identity);
            if (matched == null) {
                missing.add(alias);
            } else {
                tools.put(alias, matched);
            }
        }
    }

    /** 重新发现后同一别名可能已属于另一工具，必须用服务端原名和参数定义核对身份。 */
    private Tool findUniqueMatch(List<Tool> discovered, ToolIdentity identity) {
        Tool matched = null;
        for (Tool candidate : discovered) {
            if (!candidate.Matches(identity)) {
                continue;
            }
            if (matched != null) {
                throw new IllegalStateException("原工具对应多个候选项。");
            }
            matched = candidate;
        }
        return matched;
    }
}
