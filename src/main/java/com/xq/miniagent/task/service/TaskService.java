package com.xq.miniagent.task.service;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.task.StepView;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.TaskSubmission;

import java.util.List;

/** 已认证调用者可执行的任务操作。所有权校验在读取请求和结果之前完成。 */
public interface TaskService {

    /** 异步受理并立即返回任务，缺少幂等键时拒绝受理。 */
    TaskSubmission submit(AgentRequest request, String key, String traceId, String caller);

    /** 可省略幂等键。受理提交后等到任务结束、需要核实或等待超时，停止等待不取消任务。 */
    TaskSubmission run(AgentRequest request, String key, String traceId, String caller);

    /** 返回当前调用者的任务，未授权与不存在均抛出相同的业务异常。 */
    TaskRecord getOwned(String taskId, String caller);

    /** 返回已授权任务按步骤和尝试编号排序的记录，不含工具参数和操作正文。 */
    List<StepView> listSteps(String taskId, String caller);

    /** 按受理序号升序读取游标 after 之后的任务，limit 限 1 至 100 项，无权访问时返回空列表。 */
    List<TaskRecord> listHistory(String sessionId, long after, int limit, String caller);

    /** 仅取消调用者名下首次执行前的任务，返回提交后的任务状态，已启动时抛出冲突。 */
    TaskRecord cancel(String taskId, String caller);
}
