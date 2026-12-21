package com.xq.miniagent.core.session;

import java.util.List;

/** 以会话标识为边界恢复历史，只有任务成功才提交本次更新。 */
public interface SessionStore {

    /** 根据 sessionId 读取会话记忆，新会话返回空记忆。 */
    SessionMemory LoadMemory(String sessionId);

    /** 按序返回 sessionId 下序号大于 compressedThrough 的完整问答。 */
    List<ConversationTurn> LoadRecent(String sessionId, long compressedThrough);

    /** 将 sessionMemory 与 completedTurn 原子写入 sessionId 所属会话。 */
    void Save(String sessionId, SessionMemory sessionMemory, CompletedTurn completedTurn);
}
