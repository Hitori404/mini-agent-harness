package com.xq.miniagent.tool;

import tools.jackson.databind.node.ObjectNode;

/** 用相对路径读取当前会话的 UTF-8 文本文件，最大 64 KiB。 */
final class ReadFileTool extends LocalTool {

    private final Workspace workspace;

    /** 绑定参数解析器 arguments 和会话文件目录 workspace。 */
    ReadFileTool(ToolArguments arguments, Workspace workspace) {
        super(arguments, "read_file", "用相对路径读取当前会话的 UTF-8 文本文件，最大 64 KiB", "path");
        this.workspace = workspace;
    }

    /** 按 parameters 中的相对路径返回文件正文。 */
    @Override
    protected String executeValidated(ObjectNode parameters) {
        return workspace.readFile(parameters.get("path").stringValue());
    }

    /** 该查询不会修改会话或外部系统。 */
    @Override
    public ToolRetrySafety RetrySafety() {
        return ToolRetrySafety.READ_ONLY;
    }
}
