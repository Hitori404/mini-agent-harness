package com.xq.miniagent.task.vo;

import java.util.List;

/**
 * 按会话受理序号升序返回任务。
 * @param traceId 当前历史查询的追踪编号
 * @param tasks 本页可见任务，无权访问时与空会话一样返回空列表
 */
public record TaskHistoryVO(String traceId, List<TaskVO> tasks) {
}
