package com.xq.miniagent.task.convert;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.task.entity.TaskEntity;
import com.xq.miniagent.task.entity.TaskStepEntity;
import org.mapstruct.AfterMapping;
import org.mapstruct.BeanMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingTarget;

/** 只写入首次受理和尝试登记允许的列，保留数据库的阶段、时间及计数器默认值。 */
@Mapper(componentModel = "spring")
public interface TaskPersistenceConverter {

    /**
     * 用服务分配的编号、会话内序号和已校验请求创建待处理行。
     * key 可为空，traceId 始终使用首次受理时的追踪编号。
     */
    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "taskId", source = "taskId")
    @Mapping(target = "submissionTraceId", source = "traceId")
    @Mapping(target = "sessionId", source = "sessionId")
    @Mapping(target = "sequenceNo", source = "sequenceNo")
    @Mapping(target = "idempotencyKey", source = "key")
    @Mapping(target = "requestJson", source = "requestJson")
    @Mapping(target = "status", constant = "PENDING")
    TaskEntity toPendingTask(String taskId, String traceId, String sessionId, long sequenceNo,
                             String key, String requestJson);

    /** 用已经登记开始的执行现场和本次实际请求构造尝试行，不复制上一轮的结果与用量。 */
    @BeanMapping(ignoreByDefault = true)
    @Mapping(target = "taskId", source = "state.taskId")
    @Mapping(target = "roundNo", source = "state.round")
    @Mapping(target = "stepNo", source = "state.step")
    @Mapping(target = "attemptNo", source = "state.attempt")
    @Mapping(target = "operationId", source = "state.operationId")
    @Mapping(target = "requestJson", source = "requestJson")
    @Mapping(target = "status", constant = "RUNNING")
    TaskStepEntity toRunningStep(RunState state, String requestJson);

    /** 模型阶段没有可读取的工具调用，只有工具尝试才保存原始调用编号。 */
    @AfterMapping
    default void setCallIdentity(RunState state, @MappingTarget TaskStepEntity step) {
        if (state.phase() == RunState.Phase.CALL_MODEL) {
            step.setStepType("MODEL");
        } else {
            step.setStepType("TOOL");
            step.setCallId(state.Call().id());
        }
    }
}
