package com.xq.miniagent.session.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xq.miniagent.session.entity.SessionEntity;

/** 访问指定会话的摘要、长期记忆和压缩游标。 */
public interface SessionMapper extends BaseMapper<SessionEntity> {

    /** 按会话主键原子插入或更新整份记忆，返回 MySQL 报告的受影响行数。 */
    int upsert(SessionEntity session);
}
