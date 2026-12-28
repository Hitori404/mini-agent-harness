package com.xq.miniagent.tool;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import tools.jackson.databind.node.ObjectNode;

/**
 * 发送给 MCP 服务的 JSON-RPC 请求。通知不带 id，空参数仍按协议写为对象。
 *
 * @param <P> 当前方法的参数类型
 * @param jsonrpc JSON-RPC 协议版本
 * @param method MCP 方法名
 * @param params 方法参数，未传参数时为空对象
 * @param id 当前连接内的请求编号，通知为 null
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
@JsonPropertyOrder({"jsonrpc", "method", "params", "id"})
record McpRequest<P>(String jsonrpc, String method, P params, @JsonInclude(JsonInclude.Include.NON_NULL) Integer id) {

    /**
     * 协议初始化参数。
     *
     * @param protocolVersion 客户端支持的 MCP 版本
     * @param capabilities 客户端能力声明，按协议扩展，当前发送空对象
     * @param clientInfo 客户端标识
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonPropertyOrder({"protocolVersion", "capabilities", "clientInfo"})
    record Initialization(@JsonProperty("protocolVersion") String protocolVersion, ObjectNode capabilities,
                          @JsonProperty("clientInfo") ClientInfo clientInfo) {
    }

    /**
     * 握手时发送的客户端标识。
     *
     * @param name 客户端名称
     * @param version 客户端版本
     */
    @JsonPropertyOrder({"name", "version"})
    record ClientInfo(String name, String version) {
    }

    /**
     * 工具列表分页参数。
     *
     * @param cursor 服务端上页返回的游标，首页为空并省略该字段
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Discovery(String cursor) {
    }

    /**
     * 远端工具调用参数。
     *
     * @param name 工具在当前服务的原始名称
     * @param arguments 根据工具定义变化的参数对象
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @JsonPropertyOrder({"name", "arguments"})
    record Invocation(String name, ObjectNode arguments) {
    }
}
