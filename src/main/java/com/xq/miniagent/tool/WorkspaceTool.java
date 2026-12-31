package com.xq.miniagent.tool;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** 新工作台的文本工具，局部编辑只生成候选内容，由沙箱回执控制发布。 */
final class WorkspaceTool extends LocalTool {
    private final ObjectMapper mapper;
    private final Workspace workspace;

    WorkspaceTool(ToolArguments arguments, ObjectMapper mapper, Workspace workspace, String name,
                  String description, String... fields) {
        super(arguments, name, description, fields);
        this.mapper = mapper;
        this.workspace = workspace;
    }

    @Override
    protected String executeValidated(ObjectNode parameters) {
        return switch (Definition().name()) {
            case "list_files" -> mapper.writeValueAsString(workspace.find(""));
            case "search_files" -> {
                String query = parameters.path("query").stringValue();
                if (query.isBlank()) {
                    throw new ToolFailure("请提供非空搜索词");
                }
                yield mapper.writeValueAsString(workspace.find(query));
            }
            case "edit_file" -> workspace.edited(parameters.get("path").stringValue(),
                    parameters.get("target").stringValue(), parameters.get("replacement").stringValue());
            default -> throw new ToolFailure("不支持的工作区操作");
        };
    }

    /** {@inheritDoc} 写入结果无法确认时不得重放。 */
    @Override
    public ToolRetrySafety RetrySafety() {
        return "edit_file".equals(Definition().name()) ? ToolRetrySafety.UNKNOWN : ToolRetrySafety.READ_ONLY;
    }
}
