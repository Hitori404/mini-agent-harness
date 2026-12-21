package com.xq.miniagent.core.tool;

/**
 * 模型要求执行的一次操作。
 * @param id 当前模型轮次中唯一的调用编号
 * @param name 工具注册名
 * @param argumentsJson 原始参数文本
 */
public record ToolCall(String id, String name, String argumentsJson) {
}
