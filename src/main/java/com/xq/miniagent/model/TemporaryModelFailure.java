package com.xq.miniagent.model;

/** 可以限次重试的模型故障，单独记录服务方是否可能已经计费。 */
public final class TemporaryModelFailure extends IllegalStateException {
    private final boolean unconfirmedCost;

    /** 传入可公开的原因 message 与未确认计费标记 unconfirmedCost。 */
    public TemporaryModelFailure(String message, boolean unconfirmedCost) {
        super(message);
        this.unconfirmedCost = unconfirmedCost;
    }

    /** 没有收到可靠回复时，不能把未知用量当作零。 */
    public boolean UnconfirmedCost() {
        return unconfirmedCost;
    }
}
