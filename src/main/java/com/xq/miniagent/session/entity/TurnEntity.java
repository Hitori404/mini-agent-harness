package com.xq.miniagent.session.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/** 成功提交的一轮问答。正文、步骤和用量只用于会话持久化。 */
@Getter
@Setter
@TableName("agent_turn")
public class TurnEntity {

    /** 数据库生成的问答序号，写入前为空。 */
    @TableId(value = "turn_id", type = IdType.AUTO)
    private Long turnId;

    /** 关联记忆的会话编号。 */
    private String sessionId;

    /** 首次受理时的请求编号，全库唯一。 */
    private String traceId;

    /** 用户提交的问题。 */
    private String question;

    /** 模型最终回复。 */
    private String answer;

    /** 按执行顺序用换行符拼接的步骤摘要。 */
    private String steps;

    /** 累计输入 Token 数。 */
    private Long inputTokens;

    /** 累计输出 Token 数。 */
    private Long outputTokens;

    /** 是否包含估算用量。 */
    private Boolean estimated;

    /** 按配置单价计算的费用，未配置完整单价时为空。 */
    private BigDecimal cost;

    /** 由数据库生成的写入时间，精确到微秒。 */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Instant createdAt;
}
