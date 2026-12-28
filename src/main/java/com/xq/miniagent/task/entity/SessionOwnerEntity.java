package com.xq.miniagent.task.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 会话归属行，受理和调度都以此行为权限判断依据。 */
@Getter
@Setter
@TableName("agent_session_owner")
public class SessionOwnerEntity {

    /** 区分大小写的会话编号，也是首次绑定时使用的锁键。 */
    @TableId(value = "session_id", type = IdType.INPUT)
    private String sessionId;

    /** 已核实的调用者编号，尚未分配时为空。 */
    private String ownerId;
}
