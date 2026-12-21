package com.xq.miniagent.core.session;

/**
 * 跨请求保留的会话记忆。
 *
 * @param summary 较早对话的简短摘要
 * @param longMemory 用户明确要求保留的内容
 * @param compressedThrough 已经进入摘要的最后一轮对话序号
 */
public record SessionMemory(String summary, String longMemory, long compressedThrough) {
}
