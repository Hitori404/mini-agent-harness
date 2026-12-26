package com.xq.miniagent.tool;

/** 保存模型定义 definition、重试类型 safety、非敏感条件 condition、服务标识 serviceId 和原名 originalName。 */
public record ToolIdentity(ToolDefinition definition, ToolRetrySafety safety, String condition,
                           String serviceId, String originalName) {

    /** 首次执行时判断是否具备自动重试的必要条件，执行前仍需核对最新保证。 */
    public boolean CanRetry() {
        return safety == ToolRetrySafety.READ_ONLY
                || (safety == ToolRetrySafety.IDEMPOTENT && condition != null && !condition.isBlank());
    }
}
