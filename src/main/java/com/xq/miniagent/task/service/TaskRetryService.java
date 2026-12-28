package com.xq.miniagent.task.service;

import com.xq.miniagent.task.TaskRecord;

import java.time.LocalDateTime;

/** 处理模型暂时失败和工具调用结果不明的情况。 */
public interface TaskRetryService {

    /** 关闭当前尝试，累计费用标记。中断恢复使用原始开始时间，正常重试传空值使用数据库时间。 */
    void retry(TaskRecord task, boolean unconfirmedCost, LocalDateTime interruptedAt);

    /** 只有身份可重试的在途工具才自动退避，其余工具保留队首转为待核实。 */
    void handleLostTool(TaskRecord task, LocalDateTime interruptedAt);
}
