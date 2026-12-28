package com.xq.miniagent.task.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/** 同一会话的序号与队首，任何交接都由持有行锁的事务执行。 */
@Getter
@Setter
@TableName("agent_session_queue")
public class SessionQueueEntity {

    /** 每个会话只维护一个队列。 */
    @TableId(value = "session_id", type = IdType.INPUT)
    private String sessionId;

    /** 下一次首次受理应分配的序号，从 1 开始。 */
    private Long nextSequence;

    /** 队首任务编号，无未结束任务时为空。 */
    private String headTaskId;

    /** 由数据库维护的最后变更时间，精确到微秒。 */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private LocalDateTime updatedAt;
}
