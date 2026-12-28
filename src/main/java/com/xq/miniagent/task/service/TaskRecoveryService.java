package com.xq.miniagent.task.service;

/** 单实例启动恢复入口。 */
public interface TaskRecoveryService {

    /** 在独立事务中检查中断的队首。没有在途调用时恢复排队，其他情况按调用类型处理。 */
    void recover(String taskId);
}
