package com.xq.miniagent.agent;

import java.math.BigDecimal;
import java.util.List;

/**
 * 汇总一次任务中所有模型调用的用量及执行步骤。
 *
 * @param sessionId 会话标识
 * @param traceId 本次请求编号
 * @param reply 最终回复
 * @param steps 按顺序记录的操作，不包含消息和工具参数
 * @param inputTokens 所有轮次的输入 Token 总数
 * @param outputTokens 所有轮次的输出 Token 总数
 * @param estimated 是否包含本地估算值
 * @param cost 按配置单价计算的费用，缺少单价时为 null
 */
public record AgentResult(String sessionId, String traceId, String reply, List<String> steps,
                          long inputTokens, long outputTokens, boolean estimated, BigDecimal cost) {
}
