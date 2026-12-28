package com.xq.miniagent.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xq.miniagent.task.entity.SessionQueueEntity;
import org.apache.ibatis.annotations.Param;
import org.springframework.dao.EmptyResultDataAccessException;

import java.util.Optional;

/** 同一会话的受理、领取、取消和交接都在各自的事务中使用同一队列行锁。 */
public interface SessionQueueMapper extends BaseMapper<SessionQueueEntity> {

    /** 只在首次受理时创建队列，不重置已有序号和队首，返回受影响行数。 */
    int ensureRow(@Param("sessionId") String sessionId);

    /** 排他锁定已创建的会话队列并取得下一序号。重复请求不消耗序号。 */
    long lockNextSequence(@Param("sessionId") String sessionId);

    /** 在插入新任务后递增下一序号，仅空队列设置队首，返回受影响行数。 */
    int append(@Param("sessionId") String sessionId, @Param("taskId") String taskId);

    /** 排他锁定队列。缺行时返回空值，行存在但无队首时返回空字符串。 */
    Optional<String> selectHeadForUpdate(@Param("sessionId") String sessionId);

    /** 返回加锁后的队首编号或空字符串。缺少队列行时抛出异常并回滚当前操作。 */
    default String lockHead(String sessionId) {
        return selectHeadForUpdate(sessionId).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    /** 仅当前队首仍匹配时完成交接，无后继时传入空值。返回值须为 1，否则调用方回滚。 */
    int advance(@Param("sessionId") String sessionId, @Param("currentTaskId") String currentTaskId,
                @Param("nextTaskId") String nextTaskId);
}
