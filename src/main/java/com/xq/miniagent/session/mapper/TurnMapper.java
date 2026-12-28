package com.xq.miniagent.session.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xq.miniagent.session.entity.TurnEntity;

/** 追加已完成的问答，并按会话和问答序号读取历史。 */
public interface TurnMapper extends BaseMapper<TurnEntity> {
}
