package com.xq.miniagent.session;

import com.xq.miniagent.model.ChatMessage;

import java.util.List;

/**
 * 一次可恢复的对话快照，字段顺序与检查点保持一致。
 * @param memory 已计算但尚未提交的记忆
 * @param recent 按问答编号排序的未压缩记录
 * @param current 本次任务产生的用户、助手和工具消息
 * @param skill 首次执行时确定的技能原文，未指定时为空字符串
 * @param contextTokens 单次模型输入的估算 Token 上限
 */
public record ContextSnapshot(SessionMemory memory, List<ConversationTurn> recent,
                              List<ChatMessage> current, String skill, int contextTokens) {

    /** 复制消息和问答，避免后续压缩改变之前的快照。 */
    public ContextSnapshot {
        recent = List.copyOf(recent);
        current = List.copyOf(current);
    }
}
