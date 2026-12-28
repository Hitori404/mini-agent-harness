package com.xq.miniagent.task.convert;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.dto.TaskCreateDTO;
import com.xq.miniagent.task.vo.TaskVO;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;
import org.mapstruct.ReportingPolicy;

/** 隔离 HTTP 请求、执行器输入与任务公开字段，防止泄露检查点和内部失败分类。 */
@Mapper(componentModel = "spring", uses = TaskResultReader.class, injectionStrategy = InjectionStrategy.CONSTRUCTOR,
        unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface TaskConverter {

    /** 保持消息和技能原值，供执行器校验及幂等内容比较。 */
    AgentRequest toRequest(TaskCreateDTO input);

    /** 将状态投影与当前请求编号合并为单项响应。 */
    @Mapping(target = "traceId", source = "traceId")
    @Mapping(target = "nextRetryAt", source = "task", qualifiedByName = "retryTime")
    @Mapping(target = "error", source = "task.errorMessage")
    @Mapping(target = "result", source = "task")
    TaskVO toVO(TaskRecord task, String traceId);

    /** 仅排队等待重试的任务展示数据库截止时间，保留 LocalDateTime 的原始字符串格式。 */
    @Named("retryTime")
    default String retryTime(TaskRecord task) {
        if ("PENDING".equals(task.status()) && task.retryCount() > 0) {
            return task.nextRetryAt().toString();
        }
        return null;
    }
}
