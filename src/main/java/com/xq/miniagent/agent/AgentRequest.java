package com.xq.miniagent.agent;

/**
 * 描述用户提交的一次任务。
 *
 * @param sessionId 会话标识，重复使用同一个标识可以继续对话
 * @param message 用户消息，以“记住：”开头时将后面的内容存入长期记忆
 * @param skill 本次要加载的技能目录名，可省略
 */
public record AgentRequest(String sessionId, String message, String skill) {
}
