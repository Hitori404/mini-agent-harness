package com.xq.miniagent.tool;

import tools.jackson.databind.node.ObjectNode;

/** 用相对路径创建或覆盖当前会话的 UTF-8 文本文件，最大 64 KiB。 */
final class WriteFileTool extends LocalTool {

    private final Workspace workspace;

    /** 绑定参数解析器 arguments 和会话文件目录 workspace。 */
    WriteFileTool(ToolArguments arguments, Workspace workspace) {
        super(arguments, "write_file", "用相对路径创建或覆盖当前会话的 UTF-8 文本文件，最大 64 KiB", "path", "content");
        this.workspace = workspace;
    }

    /** 按 parameters 中的相对路径写入内容并返回写入提示。 */
    @Override
    protected String executeValidated(ObjectNode parameters) {
        return workspace.writeFile(parameters.get("path").stringValue(), parameters.get("content").stringValue());
    }
}
