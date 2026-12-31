package com.xq.miniagent.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.entity.TaskEntity;
import org.apache.ibatis.annotations.Param;
import org.springframework.dao.EmptyResultDataAccessException;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 任务查询和条件更新。变更返回受影响行数，由持有队列或任务锁的服务判断事务能否提交。 */
public interface TaskMapper extends BaseMapper<TaskEntity> {

    /** 按任务编号内部查询，无记录时返回空值。对外查询须使用带调用者限制的方法。 */
    TaskRecord getTask(@Param("taskId") String taskId);

    /** 仅在任务归属于指定调用者时读取请求和结果，未授权与不存在均返回空值。 */
    TaskRecord getOwned(@Param("taskId") String taskId, @Param("caller") String caller);

    /** 在已锁定的会话内查询非空幂等键对应的任务，首次提交时返回空值。 */
    TaskRecord findByKey(@Param("sessionId") String sessionId, @Param("key") String key);

    /** 按受理序号升序读取指定调用者的会话历史，游标为开区间，页大小由服务校验。 */
    List<TaskRecord> listHistory(@Param("sessionId") String sessionId, @Param("after") long after,
                                 @Param("limit") int limit, @Param("caller") String caller);

    /** 返回有效调用者名下运行中断的任务编号，未配置调用者时返回空列表。 */
    List<String> listInterrupted(@Param("owners") Set<String> owners);

    /** 返回有效调用者名下已到期的候选队首，每次最多 32 条，领取时仍需复核。 */
    List<String> listDue(@Param("owners") Set<String> owners);

    /** 仅对有效归属行加共享锁，返回对应会话编号。任务缺失或调用者停用时返回空值。 */
    String lockEligibleSession(@Param("taskId") String taskId, @Param("owners") Set<String> owners);

    /** 在持有队列锁后复核状态和数据库时间，到期且成功领取时返回 1。 */
    int claim(@Param("taskId") String taskId);

    /** 使用当前读取得任务并锁定到事务结束，任务缺失时返回空值。 */
    Optional<TaskRecord> selectTaskForUpdate(@Param("taskId") String taskId);

    /** 领取成功后返回当前任务，若任务行缺失则抛出异常并回滚领取。 */
    default TaskRecord lockTask(String taskId) {
        return selectTaskForUpdate(taskId).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    /** 锁定当前序号之后第一项未结束的任务并返回编号，没有后继时返回空值。 */
    String lockNextTask(@Param("sessionId") String sessionId, @Param("sequenceNo") long sequenceNo);

    /** 仅将运行中的任务标为失败，保存内部分类和可公开的原因。 */
    int fail(@Param("taskId") String taskId, @Param("kind") String kind, @Param("reason") String reason);

    /** 仅允许取消从未领取过的排队任务，已领取或已结束时返回 0。 */
    int cancel(@Param("taskId") String taskId);

    /** 随任务锁写入唯一停止意图。 */
    int requestStop(@Param("taskId") String taskId, @Param("partial") String partial);

    /** 存在已派发但没有回执的工具时不直接交接队首。 */
    boolean runningTool(String taskId);

    /** 仅在队列锁和任务锁内调用，终态不可覆盖。 */
    int finishStop(String taskId);

    /** 队列和任务加锁后读取最新停止意图，避免重复读快照遗漏并发停止。 */
    boolean hasStop(String taskId);

    /** 汇总已登记步骤的用量，保留此前的未知费用标记，不保存被拒收的模型回复。 */
    int saveRejectedUsage(@Param("taskId") String taskId, @Param("unconfirmedCost") boolean unconfirmedCost);

    /** 读取检查点列，写入前由调用者要求加锁。缺行返回空值，尚未登记时返回空字符串。 */
    Optional<String> selectCheckpoint(@Param("taskId") String taskId, @Param("lock") boolean lock);

    /** 读取指定任务的检查点，尚未登记时返回空字符串，任务行缺失时抛出异常。 */
    default String readCheckpoint(String taskId, boolean lock) {
        return selectCheckpoint(taskId, lock).orElseThrow(() -> new EmptyResultDataAccessException(1));
    }

    /** 仅在任务仍处于执行中时，原子保存已验证的完整检查点和执行阶段。 */
    int saveCheckpoint(@Param("taskId") String taskId, @Param("phase") String phase,
                       @Param("checkpointJson") String checkpointJson);

    /** 通过会话和首次受理追踪编号关联本轮问答，仅已执行至 FINISH 的任务可提交。 */
    int complete(@Param("taskId") String taskId, @Param("resultJson") String resultJson);

    /** 恢复没有在途尝试的中断任务，保留原有执行位置和已启动标记。 */
    int requeue(@Param("taskId") String taskId);

    /** 保留已领取状态，使用数据库时间延迟核实沙箱，返回受影响行数。 */
    int defer(@Param("taskId") String taskId, @Param("delayMillis") long delayMillis);

    /** 将仍在运行且工具结果不明的任务转为待核实，保持队首不变。 */
    int markUnknown(@Param("taskId") String taskId);

    /** 写入本次尝试的退避期限或最终失败信息，任务已不在执行中时返回 0。 */
    int applyRetry(TaskRetryUpdate update);

    /** 写入补录、重试或终止后的任务位置，已被其他事务核实时返回 0。 */
    int applyResolution(TaskResolutionUpdate update);
}
