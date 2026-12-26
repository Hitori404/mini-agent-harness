package com.xq.miniagent.core.model;

/**
 * 保存一次模型调用的回复和用量，供 Agent 继续执行任务和统计费用。
 *
 * @param message 可直接加入下一模型轮次的助手消息，包含正文或工具调用
 * @param inputTokens 本轮输入 Token 数
 * @param outputTokens 本轮输出 Token 数
 * @param estimated 任一用量来自本地估算时为 true
 */
public record ModelReply(ChatMessage message, long inputTokens, long outputTokens, boolean estimated) {
}
