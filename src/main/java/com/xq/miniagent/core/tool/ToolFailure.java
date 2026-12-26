package com.xq.miniagent.core.tool;

/** 工具主动报告的可预期失败。只有这类异常的消息可以反馈给模型。 */
public final class ToolFailure extends IllegalStateException {

    /** 保存可安全提供给模型的原因 message，不包含凭据、内部路径或堆栈。 */
    public ToolFailure(String message) {
        super(message);
    }
}
