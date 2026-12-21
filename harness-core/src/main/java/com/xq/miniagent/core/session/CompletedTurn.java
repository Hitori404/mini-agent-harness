package com.xq.miniagent.core.session;

import java.math.BigDecimal;
import java.util.List;

/**
 * 准备与会话记忆一起保存的完整问答。
 * @param traceId 本次任务编号
 * @param question 用户问题
 * @param answer 最终答复
 * @param steps 执行记录
 * @param inputTokens 累计输入量
 * @param outputTokens 累计输出量
 * @param estimated 用量是否包含估算
 * @param cost 按单价计算的费用，可为空
 */
public record CompletedTurn(String traceId, String question, String answer, List<String> steps,
                            long inputTokens, long outputTokens, boolean estimated, BigDecimal cost) {
}
