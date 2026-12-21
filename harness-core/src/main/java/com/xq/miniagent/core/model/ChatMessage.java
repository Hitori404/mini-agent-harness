package com.xq.miniagent.core.model;

import com.xq.miniagent.core.tool.ToolCall;

import java.util.List;

/**
 * 对话中的一条消息。
 * @param role system、user、assistant 或 tool
 * @param content 正文，助手提出工具调用时可为空
 * @param toolCalls 助手请求的全部操作
 * @param toolCallId 工具结果对应的原调用编号，其他消息为空
 */
public record ChatMessage(String role, String content, List<ToolCall> toolCalls, String toolCallId) {

    /** 固定调用顺序，防止模型返回后外部修改列表。 */
    public ChatMessage {
        toolCalls = List.copyOf(toolCalls);
    }

    /** 将角色 role 与正文 content 组合为一条无调用的文本消息。 */
    public static ChatMessage Text(String role, String content) {
        return new ChatMessage(role, content, List.of(), null);
    }

    /** 将工具正文 content 与发起调用的 callId 配对。 */
    public static ChatMessage ToolOutput(String callId, String content) {
        return new ChatMessage("tool", content, List.of(), callId);
    }
}
