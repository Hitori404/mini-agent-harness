package com.xq.miniagent.agent;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 描述用户提交的一次任务。
 *
 * @param sessionId 会话标识，重复使用同一个标识可以继续对话
 * @param message 用户消息，以“记住：”开头时将后面的内容存入长期记忆
 * @param options 按消息选择的能力与预算，旧请求缺省为空
 * @param skill 本次要加载的技能目录名，可省略
 */
public record AgentRequest(String sessionId, String message, String skill,
                           @JsonInclude(JsonInclude.Include.NON_NULL) MessageOptions options) {

    /** 旧客户端保留原有工具和预算。 */
    public AgentRequest(String sessionId, String message, String skill) {
        this(sessionId, message, skill, null);
    }

    /**
     * 在执行或受理前检查会话标识和消息。
     * @throws IllegalArgumentException 标识超出允许长度或字符范围，或消息为空白
     */
    public void Validate() {
        if (sessionId == null || !sessionId.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("sessionId 需为 1 至 64 位字母、数字、下划线或连字符。");
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message 不能为空。");
        }
    }
}
