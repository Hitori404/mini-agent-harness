package com.xq.miniagent.tool;

import tools.jackson.databind.node.ObjectNode;

import java.util.List;

/** 内置工具共用一份必填字段列表来生成定义并校验输入。 */
abstract class LocalTool implements Tool {

    private final ToolArguments arguments;
    private final ToolDefinition definition;
    private final List<String> fields;

    /** 根据解析器 arguments、工具名 name、说明 description 和必填字段 fields 生成定义。 */
    LocalTool(ToolArguments arguments, String name, String description, String... fields) {
        this.arguments = arguments;
        this.fields = List.of(fields);
        this.definition = new ToolDefinition(name, description, arguments.localSchema(fields).toString());
    }

    /** 返回当前工具的定义。 */
    @Override
    public final ToolDefinition Definition() {
        return definition;
    }

    /** 解析 argumentsJson，拒绝多余、缺少或类型不对的字段，返回具体操作结果。 */
    @Override
    public final String Execute(String argumentsJson) {
        return executeValidated(validate(argumentsJson));
    }

    /** HTTP 与直接调用共用严格的参数检查，验证本身不执行操作。 */
    final ObjectNode validate(String argumentsJson) {
        ObjectNode parameters = arguments.parse(argumentsJson);
        if (parameters.size() != fields.size()) {
            throw new ToolFailure("请按工具定义提供所有必填参数，并移除多余参数");
        }
        // 按登记时的定义检查每个必填字符串。
        for (String field : fields) {
            if (!parameters.path(field).isString()) {
                throw new ToolFailure("工具参数 " + field + " 必须是字符串");
            }
        }
        return parameters;
    }

    /** 使用已校验的 parameters 执行具体操作并返回文本。 */
    protected abstract String executeValidated(ObjectNode parameters);
}
