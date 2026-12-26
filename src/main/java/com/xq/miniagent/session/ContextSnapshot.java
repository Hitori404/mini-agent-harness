package com.xq.miniagent.session;

import com.xq.miniagent.model.ChatMessage;
import java.util.List;

/** 保存记忆变更 memory、近期问答 recent、当前消息 current、技能原文 skill 和预算 contextTokens。 */
public record ContextSnapshot(SessionMemory memory, List<ConversationTurn> recent,
                              List<ChatMessage> current, String skill, int contextTokens) {

    /** 复制消息和问答，避免后续压缩改变之前的快照。 */
    public ContextSnapshot {
        recent = List.copyOf(recent);
        current = List.copyOf(current);
    }
}
