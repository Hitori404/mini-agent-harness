package com.xq.miniagent.tool;

/**
 * 存入检查点的工具身份，用于恢复原目录和校验重试条件。
 *
 * @param definition 当时提供给模型的工具定义
 * @param safety 操作的重试安全性
 * @param condition 非敏感的幂等条件标识，未提供时可为空
 * @param serviceId 远端服务标识，本地工具为空
 * @param originalName 本地登记名或远端原名，不随模型别名变化
 */
public record ToolIdentity(ToolDefinition definition, ToolRetrySafety safety, String condition,
                           String serviceId, String originalName) {

    /** 首次执行时判断是否具备自动重试的必要条件，执行前仍需核对最新保证。 */
    public boolean CanRetry() {
        return safety == ToolRetrySafety.READ_ONLY
                || (safety == ToolRetrySafety.IDEMPOTENT && condition != null && !condition.isBlank());
    }
}
