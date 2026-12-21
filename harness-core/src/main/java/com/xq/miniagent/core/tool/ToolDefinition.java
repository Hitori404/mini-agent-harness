package com.xq.miniagent.core.tool;

/**
 * 模型可见的工具描述。
 * @param name 注册名
 * @param description 用途
 * @param parametersJson 参数结构的 JSON Schema 文本
 */
public record ToolDefinition(String name, String description, String parametersJson) {
}
