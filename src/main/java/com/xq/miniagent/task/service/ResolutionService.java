package com.xq.miniagent.task.service;

import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.dto.ResolutionDTO;

/** 管理员核实工具操作结果的事务入口。 */
public interface ResolutionService {

    /** 只处理当前 UNKNOWN 队首的指定操作和尝试，返回已生效的任务，重复或过期决定抛出冲突。 */
    TaskRecord resolve(String taskId, ResolutionDTO resolution);
}
