package com.xq.miniagent.mcp;

import com.xq.miniagent.tool.McpSession;
import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.tool.ToolFailure;
import com.xq.miniagent.tool.UnknownToolOutcome;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * 兼容原有 Java 客户端的包名和方法签名。应用与独立执行器共用 {@link McpSession} 的会话实现。
 * 每个实例只服务一次任务，调用方负责关闭。
 */
public class McpClient implements AutoCloseable {
    private final McpSession session;

    /** 使用 HTTP 或 HTTPS 地址和 JSON 解析器创建会话。空地址禁用远端工具，无效地址抛出 IllegalStateException。 */
    public McpClient(String url, ObjectMapper objectMapper) {
        session = new McpSession(url, objectMapper);
    }

    /** 按远端顺序返回全部分页的目录，未配置时为空。非法目录或超出页数上限时抛出 IllegalStateException。 */
    public List<ToolDefinition> ListTools() {
        return session.listTools();
    }

    /**
     * 按远端原名调用并返回结构化结果或文本。明确失败抛出 {@link ToolFailure}，
     * 无法确认是否执行时抛出 {@link UnknownToolOutcome}，调用方不得自动重发。
     */
    public String Call(String name, ObjectNode arguments) {
        return session.call(name, arguments);
    }

    /** 返回已配置端点的稳定摘要，用于恢复时核对服务身份。 */
    public String ServiceId() {
        return session.serviceId();
    }

    /** 释放已建立的会话。重复关闭不会重复发送删除请求。 */
    @Override
    public void close() {
        session.close();
    }
}
