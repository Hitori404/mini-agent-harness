package com.xq.miniagent.model;

/** 回复不可用于继续执行，但仍保留服务端已报告的计费数据。 */
public final class RejectedModelReply extends IllegalStateException {
    private final Long input;
    private final Long output;

    /** 保留可展示原因 reason，以及可能分别缺失的 input 和 output 用量。 */
    public RejectedModelReply(String reason, Long input, Long output) {
        super(reason);
        this.input = input;
        this.output = output;
    }

    /** 返回已知输入用量，未知时为空。 */
    public Long Input() {
        return input;
    }

    /** 返回已知输出用量，未知时为空。 */
    public Long Output() {
        return output;
    }

    /** 任一项未知时，失败回复的计费不能完全确认。 */
    public boolean UnconfirmedCost() {
        return input == null || output == null;
    }
}
