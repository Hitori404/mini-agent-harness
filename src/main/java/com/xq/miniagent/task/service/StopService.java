package com.xq.miniagent.task.service;

import com.xq.miniagent.task.TaskRecord;

/** 仅会话所有者可请求停止，持久化后才中断模型。 */
public interface StopService {
    /** 按任务幂等记录意图，返回当前状态。已派发的工具需等回执或人工核实。 */
    TaskRecord stop(String taskId, String caller);
}
