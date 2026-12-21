package com.xq.miniagent.core.tool;

/**
 * 具体调用的反馈。
 * @param callId 原调用编号
 * @param success 是否执行成功
 * @param content 可传回模型的结果或失败提示
 */
public record ToolResult(String callId, boolean success, String content) {
}
