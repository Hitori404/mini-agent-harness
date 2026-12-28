package com.xq.miniagent.tool;

/** 丢失响应时，只有只读和仍满足原保证的幂等操作可自动重试。 */
public enum ToolRetrySafety {
    /** 只读操作，核对身份后可重放。 */
    READ_ONLY,

    /** 仅在原幂等条件仍生效时允许重放。 */
    IDEMPOTENT,

    /** 重复执行会产生额外副作用，禁止自动重放。 */
    NON_IDEMPOTENT,

    /** 工具未声明重试保证，按禁止自动重放处理。 */
    UNKNOWN
}
