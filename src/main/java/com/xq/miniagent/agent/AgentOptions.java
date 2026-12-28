package com.xq.miniagent.agent;

import java.math.BigDecimal;

/**
 * 设置模型输入预算和计费单价。
 *
 * @param contextTokens 单次模型输入预算
 * @param inputPrice 每百万输入 Token 的单价，未配置时为 null
 * @param outputPrice 每百万输出 Token 的单价，未配置时为 null
 */
public record AgentOptions(int contextTokens, BigDecimal inputPrice, BigDecimal outputPrice) {

    /**
     * 检查配置，给系统说明、工具定义和用户问题预留基本空间。
     *
     * @param contextTokens 输入预算
     * @param inputPrice 每百万输入 Token 的单价
     * @param outputPrice 每百万输出 Token 的单价
     * @throws IllegalArgumentException 预算小于 1024 或任意已设置的单价为负数
     */
    public AgentOptions {
        if (contextTokens < 1024) {
            throw new IllegalArgumentException("AGENT_CONTEXT_TOKENS 至少为 1024。");
        }
        if ((inputPrice != null && inputPrice.signum() < 0) || (outputPrice != null && outputPrice.signum() < 0)) {
            throw new IllegalArgumentException("Token 单价不能为负数。");
        }
    }

    /**
     * 按输入、输出单价分别计算费用。
     *
     * @param inputTokens 本次请求的全部输入 Token
     * @param outputTokens 本次请求的全部输出 Token
     * @return 两部分费用之和，未配置完整单价时返回 null
     */
    public BigDecimal Cost(long inputTokens, long outputTokens) {
        if (inputPrice == null || outputPrice == null) {
            return null;
        }
        BigDecimal inputCost = inputPrice.multiply(BigDecimal.valueOf(inputTokens));
        BigDecimal outputCost = outputPrice.multiply(BigDecimal.valueOf(outputTokens));
        return inputCost.add(outputCost).movePointLeft(6);
    }
}
