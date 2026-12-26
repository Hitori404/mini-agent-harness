package com.xq.miniagent.tool;

import com.xq.miniagent.mcp.McpClient;

/**
 * 将模型可见的工具绑定到当前 MCP 会话。
 * @param definition 模型使用的名称、用途和参数定义
 * @param remoteName 远端服务登记的原名
 * @param client 本次任务使用的客户端
 * @param arguments 参数解析器
 */
record McpTool(ToolDefinition definition, String remoteName, McpClient client, ToolArguments arguments)
        implements Tool {

    /** 返回模型可见的工具定义。 */
    @Override
    public ToolDefinition Definition() {
        return definition;
    }

    /** 将 argumentsJson 解析为对象后使用原名调用服务，返回结构化结果或文本。 */
    @Override
    public String Execute(String argumentsJson) {
        return client.Call(remoteName, arguments.Parse(argumentsJson));
    }

    /** 保存服务、原名和模型可见的定义。 */
    @Override
    public ToolIdentity Identity() {
        return new ToolIdentity(definition, RetrySafety(), IdempotencyCondition(), client.ServiceId(), remoteName);
    }

    /** 核对 original 对应的端点、原名和参数结构，忽略发现顺序产生的新别名。 */
    @Override
    public boolean Matches(ToolIdentity original) {
        return client.ServiceId().equals(original.serviceId()) && remoteName.equals(original.originalName())
                && arguments.Parse(definition.parametersJson()).equals(arguments.Parse(original.definition().parametersJson()));
    }
}
