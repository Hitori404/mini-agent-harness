package com.xq.miniagent.task;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * HTTP 任务的审批和进度配置。
 * @param approvalEnabled 首次受理时是否启用审批
 * @param approvalTimeout 每次新申请的有效时长，最小 1 毫秒
 * @param heartbeat SSE 心跳间隔，最小 1 毫秒
 */
@Component
public record TaskProgressSettings(@Value("${agent.approval.enabled:false}") boolean approvalEnabled,
                                   @Value("${agent.approval.timeout:30m}") Duration approvalTimeout,
                                   @Value("${agent.events.heartbeat:15s}") Duration heartbeat) {

    /** 提前拒绝无效或无法换算为纳秒的配置，防止调度后才发现时限不可用。 */
    public TaskProgressSettings {
        if (approvalTimeout.toNanos() < 1_000_000 || heartbeat.toNanos() < 1_000_000) {
            throw new IllegalArgumentException("审批时限和事件心跳间隔至少为 1 毫秒。");
        }
    }
}
