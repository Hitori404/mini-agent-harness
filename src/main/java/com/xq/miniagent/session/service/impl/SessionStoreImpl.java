package com.xq.miniagent.session.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xq.miniagent.session.CompletedTurn;
import com.xq.miniagent.session.ConversationTurn;
import com.xq.miniagent.session.SessionMemory;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.session.convert.SessionConverter;
import com.xq.miniagent.session.entity.SessionEntity;
import com.xq.miniagent.session.entity.TurnEntity;
import com.xq.miniagent.session.mapper.SessionMapper;
import com.xq.miniagent.session.mapper.TurnMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** 按区分大小写的会话编号读写 MySQL，沿用原存储 Bean 名，供直接执行和任务提交共用。 */
@Repository("jdbcSessionStore")
@RequiredArgsConstructor
public class SessionStoreImpl implements SessionStore {

    private final SessionMapper sessionMapper;
    private final TurnMapper turnMapper;
    private final SessionConverter converter;

    /** {@inheritDoc} 首次加载只返回空记忆，不创建会话行。 */
    @Override
    public SessionMemory LoadMemory(String sessionId) {
        SessionEntity session = sessionMapper.selectById(sessionId);
        return session == null ? new SessionMemory("", "", 0) : converter.toMemory(session);
    }

    /** {@inheritDoc} 游标按数据库分配的问答编号比较，不读取历史步骤和费用。 */
    @Override
    public List<ConversationTurn> LoadRecent(String sessionId, long compressedThrough) {
        List<TurnEntity> turns = turnMapper.selectList(Wrappers.<TurnEntity>lambdaQuery()
                .select(TurnEntity::getTurnId, TurnEntity::getQuestion, TurnEntity::getAnswer)
                .eq(TurnEntity::getSessionId, sessionId)
                .gt(TurnEntity::getTurnId, compressedThrough)
                .orderByAsc(TurnEntity::getTurnId));
        return converter.toConversationTurns(turns);
    }

    /** {@inheritDoc} 加入任务完成事务，问答写入或后续队首交接失败时一并回滚记忆。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void Save(String sessionId, SessionMemory sessionMemory, CompletedTurn completedTurn) {
        sessionMapper.upsert(converter.toSessionEntity(sessionId, sessionMemory));
        turnMapper.insert(converter.toTurnEntity(sessionId, completedTurn));
    }
}
