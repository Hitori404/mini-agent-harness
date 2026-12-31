package com.xq.miniagent.task.mapper;

import com.xq.miniagent.task.enums.TaskEventType;
import org.apache.ibatis.annotations.Param;

import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;

/** 仅写入公开进度字段，全部查询都以任务内编号为序。 */
public interface TaskEventMapper {

    /** 事务内预留下一个编号。升级前的任务只为新发生的业务变化建计数行。 */
    int advance(@Param("taskId") String taskId);

    /** 从任务行取得当时状态、从步骤行取得耗时，与业务变更一起提交。 */
    int append(Entry entry);

    /** 只汇总步骤表，排除回放或重复消费终态时二次累计。 */
    Totals totals(@Param("taskId") String taskId);

    /** 领取前锁定读取首次执行标记，防止重启或重试再次产生开始事件。 */
    boolean firstClaim(@Param("taskId") String taskId);

    /** 只统计已知用量，无回复时令牌数为空。 */
    record Totals(BigInteger inputTokens, BigInteger outputTokens, boolean estimated, boolean unconfirmedCost) {
    }

    /** 取得已提交的事件上界和当前终态标识，无权限或任务缺失时为空。 */
    Cursor cursor(@Param("taskId") String taskId, @Param("caller") String caller);

    /** 只读开区间后一页，读取时再次核验归属。 */
    List<Row> page(@Param("taskId") String taskId, @Param("caller") String caller, @Param("after") long after);

    /** 追加事件时只接收白名单元数据，usageJson 只能由结构化的用量对象生成。 */
    record Entry(String taskId, TaskEventType eventType, String message, Integer roundNo, Integer stepNo,
                 Integer attemptNo, String toolName, String approvalId, String usageJson) {
    }

    /** 只读取任务编号、最大已提交编号和结束标识，避免每次轮询读取完整任务。 */
    record Cursor(String taskId, long latest, boolean terminal) {
    }

    /** 已持久化的公开字段，时间及状态不可根据最新任务重新计算。 */
    record Row(String taskId, long eventId, TaskEventType eventType, LocalDateTime timestamp,
               String status, String message, Integer roundNo, Integer stepNo, Integer attemptNo,
               String toolName, String approvalId, Long durationMs, String usageJson) {
    }
}
