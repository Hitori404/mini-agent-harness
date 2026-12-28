package com.xq.miniagent.agent;

/**
 * Agent 核心接口。接收一条会话消息，返回最终回答和本次执行记录。
 */
public interface Agent {

    /**
     * 在指定会话中完成一次任务，成功后一起提交问答和记忆，已完成的外部操作不会随提交失败回滚。
     *
     * @param agentRequest 会话、用户消息和可选技能
     * @param traceId 串联本次模型和工具调用的请求编号
     * @return 回答、步骤和累计用量
     * @throws IllegalArgumentException 请求无效或本轮输入超过配置预算
     * @throws IllegalStateException 模型或工具无法继续执行
     */
    AgentResult Run(AgentRequest agentRequest, String traceId);
}
