package com.xq.miniagent.tool;

/** 外部操作可能已经生效。停止当前执行，禁止将异常当作工具结果再交给模型。 */
public final class UnknownToolOutcome extends RuntimeException {

    /** 使用固定提示，避免原始连接异常泄露凭据。 */
    public UnknownToolOutcome() {
        super("无法确认工具操作是否已生效。");
    }
}
