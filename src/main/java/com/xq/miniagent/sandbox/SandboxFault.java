package com.xq.miniagent.sandbox;

/** 沙箱故障只暴露分类，底层响应和连接参数不得进入任务结果或日志。 */
public final class SandboxFault extends IllegalStateException {
    /** 决定是否能重试准备工作、等待核对或立即停止。 */
    public enum Kind {
        /** 准备阶段已知未派发工具，可有限重试。 */
        UNAVAILABLE,
        /** 创建或停用未确认，只能核对已有记录。 */
        UNCERTAIN,
        /** 隔离、归属或协议检查未通过。 */
        REJECTED,
        /** 管理服务已明确确认原实例不存在。 */
        MISSING
    }

    private final Kind kind;

    /** 使用固定分类记录失败。 */
    public SandboxFault(Kind kind) {
        this(kind, null);
    }

    /** 保留供内部诊断的原因，对外只返回固定分类。 */
    public SandboxFault(Kind kind, Throwable cause) {
        super(kind.name(), cause);
        this.kind = kind;
    }

    /** 返回本次故障类别。 */
    public Kind kind() {
        return kind;
    }
}
