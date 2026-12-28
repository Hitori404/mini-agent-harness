package com.xq.miniagent.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.xq.miniagent.task.entity.SessionOwnerEntity;
import org.apache.ibatis.annotations.Param;
import org.springframework.dao.EmptyResultDataAccessException;

import java.util.Optional;

/** 受理事务先锁定会话归属，再核实已有数据并决定是否绑定。 */
public interface SessionOwnerMapper extends BaseMapper<SessionOwnerEntity> {

    /** 确保归属行存在，保留已有调用者，返回数据库报告的受影响行数。 */
    int ensureRow(@Param("sessionId") String sessionId);

    /** 排他锁定归属行。无行时返回空值，已存在但未分配时返回空字符串。 */
    Optional<String> selectOwnerForUpdate(@Param("sessionId") String sessionId);

    /** 返回加锁后的归属编号，未分配时为空字符串。缺行抛出异常，禁止视为可认领。 */
    default String lockOwner(String sessionId) {
        return selectOwnerForUpdate(sessionId).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    /** 检查是否已有记忆、队列或任务。任一存在时禁止首次请求自动认领。 */
    boolean hasSessionData(@Param("sessionId") String sessionId);

    /** 仅在调用方已锁定并核实全新会话后，写入指定调用者并返回受影响行数。 */
    default int bindOwner(String sessionId, String caller) {
        return update(Wrappers.<SessionOwnerEntity>lambdaUpdate()
                .set(SessionOwnerEntity::getOwnerId, caller)
                .eq(SessionOwnerEntity::getSessionId, sessionId));
    }
}
