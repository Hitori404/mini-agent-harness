package com.xq.miniagent.tool;

import tools.jackson.databind.node.ObjectNode;

import java.time.OffsetDateTime;

/** 获取服务器当前日期、时间和时区偏移量。 */
final class CurrentTimeTool extends LocalTool {

    /** 绑定参数解析器 arguments。 */
    CurrentTimeTool(ToolArguments arguments) {
        super(arguments, "current_time", "获取服务器当前日期、时间和时区偏移量");
    }

    /** parameters 为空对象，返回当前时间。 */
    @Override
    protected String executeValidated(ObjectNode parameters) {
        return OffsetDateTime.now().toString();
    }

    /** 该查询不会修改会话或外部系统。 */
    @Override
    public ToolRetrySafety RetrySafety() {
        return ToolRetrySafety.READ_ONLY;
    }
}
