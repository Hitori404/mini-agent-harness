package com.xq.miniagent.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.task.StepView;
import com.xq.miniagent.task.entity.TaskStepEntity;
import org.apache.ibatis.annotations.Param;
import org.springframework.dao.EmptyResultDataAccessException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** 管理外部调用的尝试行。条件更新返回受影响行数，调用方与任务状态在同一事务内核对。 */
public interface TaskStepMapper extends BaseMapper<TaskStepEntity> {
    /** 按数据库时间和已登记的全部尝试计量，覆盖恢复、重试与等待。 */
    Consumption consumed(String taskId);

    /** 受理至今秒数、已派发工具次数与累计 Token。 */
    record Consumption(long seconds, long calls, long tokens) {
    }


    /** 按步骤和尝试的序号返回公开记录，不读取请求、结果正文和核实理由。 */
    List<StepView> listSteps(@Param("taskId") String taskId);

    /** 将已明确失败任务中仍在执行的尝试一并关闭，返回关闭的行数。 */
    int failRunning(@Param("taskId") String taskId);

    /** 仅保存拒收模型回复的用量和失败状态，两种用量均可独立为空。 */
    int rejectModel(@Param("taskId") String taskId, @Param("inputTokens") Long inputTokens,
                    @Param("outputTokens") Long outputTokens, @Param("estimated") boolean estimated,
                    @Param("unconfirmedCost") boolean unconfirmedCost);

    /** 结束仍在执行的指定尝试。工具结果传入空的 reply，计费列保持空值。 */
    int finish(@Param("attempt") StepAttempt attempt, @Param("status") String status,
               @Param("resultJson") String resultJson, @Param("reply") ModelReply reply);

    /** 恢复时锁定仍未结束的尝试，返回其数据库开始时间，不存在或已结束时返回空值。 */
    LocalDateTime lockRunningStart(@Param("attempt") StepAttempt attempt);

    /** 查询并锁定指定尝试，缺少该尝试时返回空值。 */
    Optional<String> selectStatusForUpdate(@Param("attempt") StepAttempt attempt);

    /** 返回待检查工具尝试的当前状态。记录缺失时抛出异常，禁止据此安排重试。 */
    default String lockStatus(StepAttempt attempt) {
        return selectStatusForUpdate(attempt).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    /** 按重试策略关闭当前尝试并记录本次费用是否无法确认，仅执行中的尝试可修改。 */
    int closeAttempt(@Param("attempt") StepAttempt attempt, @Param("status") String status,
                     @Param("unconfirmedCost") boolean unconfirmedCost);

    /** 将仍在运行或先前已安排重试的工具尝试置为待核实，不自动重放。 */
    int markUnknown(@Param("attempt") StepAttempt attempt);

    /** 仅核实尚无决定的当前 UNKNOWN 尝试，只有补录成功时提供结果正文。 */
    int resolve(@Param("attempt") StepAttempt attempt, @Param("decision") String decision,
                @Param("reason") String reason, @Param("resultJson") String resultJson,
                @Param("status") String status);
}
