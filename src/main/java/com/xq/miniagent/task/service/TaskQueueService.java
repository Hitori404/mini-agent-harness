package com.xq.miniagent.task.service;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.task.TaskRecord;

/** 管理会话归属、受理序号与队首交接。所有队列写入都在模型和工具调用之外完成。 */
public interface TaskQueueService {

    /**
     * 在一个事务中核验归属、按可空幂等键判重并排队，返回首次受理的记录。
     * 同键异内容抛出冲突，已有未分配的数据和他人会话均按不存在处理。
     */
    TaskRecord enqueue(AgentRequest request, String key, String traceId, String caller);

    /** 在同一受理事务中校验可选的跨服务续聊确认值，幂等重查无需再次授权。 */
    TaskRecord enqueue(AgentRequest request, String key, String traceId, String caller, String confirmation);

    /** 仅供已取得执行权的内部操作或管理核实按编号查询。任务缺失时抛出业务异常。 */
    TaskRecord getTask(String taskId);

    /** 在调用方事务中锁定会话队列，判断指定任务是否仍为队首。 */
    boolean isHead(String sessionId, String taskId);

    /** 锁定并确认任务仍为队首，已离开时抛出冲突，阻止旧尝试继续写入。 */
    void requireHead(TaskRecord task);

    /** 在结束当前任务的同一事务内锁定下一项并交接队首，交接失败时回滚整个事务。 */
    void advance(TaskRecord task);
}
