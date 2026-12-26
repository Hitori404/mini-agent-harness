package com.xq.miniagent.tool;

/** 一项可登记的操作，由实现解释参数和执行具体动作。 */
public interface Tool {

    /** 返回本工具可供模型使用的名称、用途和参数定义。 */
    ToolDefinition Definition();

    /**
     * 校验 argumentsJson 并返回执行结果。其他未预期异常会中止任务。
     * @throws ToolFailure 参数或操作失败时，携带可以交给模型的提示
     */
    String Execute(String argumentsJson);

    /** 提供执行信息 context，旧工具仍只接收 argumentsJson。 */
    default String Execute(String argumentsJson, ToolExecutionContext context) {
        return Execute(argumentsJson);
    }

    /** 未声明的工具保守处理为未知。 */
    default ToolRetrySafety RetrySafety() {
        return ToolRetrySafety.UNKNOWN;
    }

    /** 返回远端当前仍保证的幂等条件标识。缺失或变化时禁止重放。 */
    default String IdempotencyCondition() {
        return null;
    }

    /** 返回恢复时需要核对的身份和重试保证。 */
    default ToolIdentity Identity() {
        return new ToolIdentity(Definition(), RetrySafety(), IdempotencyCondition(), null, Definition().name());
    }

    /** 本地工具必须沿用 original 的名称和参数定义。 */
    default boolean Matches(ToolIdentity original) {
        return original.serviceId() == null && Definition().name().equals(original.originalName())
                && Definition().parametersJson().equals(original.definition().parametersJson());
    }
}
