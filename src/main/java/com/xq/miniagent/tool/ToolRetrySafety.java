package com.xq.miniagent.tool;

/** 丢失响应时，只有只读和仍满足原保证的幂等操作可自动重试。 */
public enum ToolRetrySafety {
    READ_ONLY, IDEMPOTENT, NON_IDEMPOTENT, UNKNOWN
}
