package com.xq.miniagent.tool;

/**
 * 将模型可见的工具绑定到当前 MCP 会话。
 * @param definition 模型使用的名称、用途和参数定义
 * @param remoteName 远端服务登记的原名
 * @param session 本次任务使用的远端会话
 * @param arguments 参数解析器
 */
record McpTool(ToolDefinition definition, String remoteName, McpSession session, ToolArguments arguments)
        implements Tool {

    /** 返回模型可见的工具定义。 */
    @Override
    public ToolDefinition Definition() {
        return definition;
    }

    /** 将 argumentsJson 解析为对象后使用原名调用服务，返回结构化结果或文本。 */
    @Override
    public String Execute(String argumentsJson) {
        return session.call(remoteName, arguments.parse(argumentsJson));
    }

    /** 保存服务、原名和模型可见的定义。 */
    @Override
    public ToolIdentity Identity() {
        return new ToolIdentity(definition, RetrySafety(), IdempotencyCondition(), session.serviceId(), remoteName);
    }

    /** 核对 original 对应的端点、原名和参数结构，忽略发现顺序产生的新别名。 */
    @Override
    public boolean Matches(ToolIdentity original) {
        if (!session.serviceId().equals(original.serviceId()) || !remoteName.equals(original.originalName())) {
            return false;
        }
        // 只比较参数结构，避免 JSON 对象字段顺序的差异阻止合法恢复。
        return arguments.parse(definition.parametersJson())
                .equals(arguments.parse(original.definition().parametersJson()));
    }
}
