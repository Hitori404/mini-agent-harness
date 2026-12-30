package com.xq.miniagent.tool;

import com.xq.miniagent.sandbox.SandboxLease;
import tools.jackson.databind.node.ObjectNode;

/** 复用内置工具的定义与校验。容器只取得获准文本，不取得用户路径、调用凭据或执行权限。 */
record SandboxTool(LocalTool original, Workspace workspace, SandboxLease lease) implements Tool {

    /** {@inheritDoc} */
    @Override
    public ToolDefinition Definition() {
        return original.Definition();
    }

    /** {@inheritDoc} */
    @Override
    public ToolRetrySafety RetrySafety() {
        return original.RetrySafety();
    }

    /** 沙箱操作必须携带已登记的任务尝试。 */
    @Override
    public String Execute(String argumentsJson) {
        throw new IllegalStateException("缺少工具尝试。");
    }

    /** {@inheritDoc} 拒收与获准版本不同的返回内容，避免把容器中的残留数据带回模型。 */
    @Override
    public String Execute(String argumentsJson, ToolExecutionContext context) {
        if (context == null) {
            throw new IllegalStateException("缺少工具尝试。");
        }
        ObjectNode args = original.validate(argumentsJson);
        return switch (Definition().name()) {
            case "current_time" -> lease.currentTime();
            case "read_file" -> {
                String text = workspace.readFile(args.get("path").stringValue());
                yield requireSame(text, lease.read(text));
            }
            case "write_file" -> {
                String path = args.get("path").stringValue();
                String content = args.get("content").stringValue();
                workspace.validateWrite(path, content);
                String result = requireSame(content, lease.write(content));
                yield workspace.publish(path, result, replace -> lease.commit(context, argumentsJson, replace));
            }
            default -> throw new IllegalStateException("未授权的内置工具。");
        };
    }

    private String requireSame(String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new UnknownToolOutcome();
        }
        return actual;
    }
}
