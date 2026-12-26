package com.xq.miniagent.core.session;

/**
 * 一轮完整的对话。压缩时成对处理问题和回答。
 *
 * @param turnId 数据库生成的对话序号
 * @param question 用户消息
 * @param answer 最终回复
 */
public record ConversationTurn(long turnId, String question, String answer) {
}
