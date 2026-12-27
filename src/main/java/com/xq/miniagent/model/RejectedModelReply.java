package com.xq.miniagent.model;

/** 回复不可用于继续执行，仅保留计费数据和拒收原因，不携带回复正文。 */
public final class RejectedModelReply extends IllegalStateException {
    private final Long input;
    private final Long output;
    private final boolean estimated;
    private final boolean rejectedByCheckpoint;

    /** 保留可展示原因 reason，以及可能分别缺失的 input 和 output 用量。 */
    public RejectedModelReply(String reason, Long input, Long output) {
        super(reason);
        this.input = input;
        this.output = output;
        this.estimated = false;
        this.rejectedByCheckpoint = false;
    }

    /** 从检查点拒收的 reply 提取本次用量，避免将敏感内容带入失败记录。 */
    public RejectedModelReply(ModelReply reply) {
        super("模型回复无法保存到检查点。");
        this.input = reply.inputTokens();
        this.output = reply.outputTokens();
        this.estimated = reply.estimated();
        this.rejectedByCheckpoint = true;
    }

    /** 返回已知输入用量，未知时为空。 */
    public Long Input() {
        return input;
    }

    /** 返回已知输出用量，未知时为空。 */
    public Long Output() {
        return output;
    }

    /** 本次用量是否包含本地估算。 */
    public boolean Estimated() {
        return estimated;
    }

    /** 区分检查点校验失败和模型协议错误，保留原有的任务失败分类。 */
    public boolean RejectedByCheckpoint() {
        return rejectedByCheckpoint;
    }

    /** 任一项未知时，失败回复的计费不能完全确认。 */
    public boolean UnconfirmedCost() {
        return input == null || output == null;
    }
}
