package com.xq.miniagent.session.convert;

import com.xq.miniagent.session.CompletedTurn;
import com.xq.miniagent.session.ConversationTurn;
import com.xq.miniagent.session.SessionMemory;
import com.xq.miniagent.session.entity.SessionEntity;
import com.xq.miniagent.session.entity.TurnEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

import java.util.List;

/** 将会话编号和领域数据转换为存储行，读取时只暴露上下文所需字段。 */
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface SessionConverter {

    /** 将已存在的会话行还原为记忆和压缩游标。 */
    SessionMemory toMemory(SessionEntity session);

    /** 保持查询顺序，将每条问答的编号、问题和答案交给上下文。 */
    List<ConversationTurn> toConversationTurns(List<TurnEntity> turns);

    /** 将存储入口提供的会话编号与本次更新后的完整记忆组合成一行。 */
    @Mapping(target = "sessionId", source = "sessionId")
    SessionEntity toSessionEntity(String sessionId, SessionMemory memory);

    /** 沿用问答的受理请求编号，主键与创建时间交给数据库。 */
    @Mapping(target = "sessionId", source = "sessionId")
    @Mapping(target = "turnId", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    TurnEntity toTurnEntity(String sessionId, CompletedTurn turn);

    /** 将非空步骤列表按原存储格式拼接，空列表写入空字符串。 */
    default String joinSteps(List<String> steps) {
        return String.join("\n", steps);
    }
}
