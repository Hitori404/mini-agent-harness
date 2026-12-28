package com.xq.miniagent.task.vo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;

/** 只公开两种已知的任务结果。历史结果中的会话及受理编号不能覆盖本次请求的标识。 */
public sealed interface TaskResultVO {

    /**
     * 成功问答总是包含费用字段。
     * @param reply 最终回答
     * @param steps 已完成的操作摘要
     * @param inputTokens 累计输入量
     * @param outputTokens 累计输出量
     * @param estimated 是否包含估算
     * @param cost 缺少单价时为 null
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Answer(String reply, List<String> steps, long inputTokens, long outputTokens, boolean estimated,
                  BigDecimal cost) implements TaskResultVO {
    }

    /**
     * 拒收的模型回复不展示正文。MySQL 对多轮 BIGINT 求和可能超出单次调用的 long 范围。
     * @param inputTokens 累计输入量，未知时为 null
     * @param outputTokens 累计输出量，未知时为 null
     * @param estimated 是否包含估算
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Usage(BigInteger inputTokens, BigInteger outputTokens, boolean estimated) implements TaskResultVO {
    }
}
