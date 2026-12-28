package com.xq.miniagent.agent;

/** 为调度器暴露可恢复执行能力，普通调用方仍只需实现或依赖 {@link Agent}。 */
public interface ResumableAgent extends Agent {

    /**
     * 从最后一个已提交的检查点继续执行，返回待提交的最终现场。调用方负责领取任务及串行提交问答。
     * @param request 与已有检查点一致的原始请求
     * @param taskId 在所有尝试间保持不变的任务编号
     * @param checkpoints 该任务独占的检查点存储，传入 null 时从头执行且不保存现场
     * @return 已到达 {@link RunState.Phase#FINISH} 的现场，恢复已完成任务不会再次调用外部服务
     * @throws IllegalArgumentException 请求无效或检查点与本次任务不匹配
     * @throws IllegalStateException 模型、工具或当前执行位置异常，调用方需按故障类别判断能否重试
     */
    RunState Resume(AgentRequest request, String taskId, CheckpointStore checkpoints);
}
