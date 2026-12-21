package com.xq.miniagent.core.model;

import com.xq.miniagent.core.tool.ToolDefinition;

import java.util.List;

/** 模型实现负责协议转换与整轮响应校验，执行循环只处理统一消息。 */
public interface ChatModel {

    /** 将 messages 和可用工具 definitions 发送给模型，返回助手消息和本轮用量。 */
    ModelReply Chat(List<ChatMessage> messages, List<ToolDefinition> definitions);

    /** 在本地估算 messages 与 definitions 的合计输入量，不发出网络请求。 */
    long EstimateInput(List<ChatMessage> messages, List<ToolDefinition> definitions);
}
