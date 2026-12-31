package com.xq.miniagent.task;

import com.xq.miniagent.agent.MessageOptions.Budget;
import com.xq.miniagent.task.mapper.TaskStepMapper.Consumption;

/** 工作台任务累计上限，按已提交的尝试检查。无新选项的旧调用不启用扩展上限。 */
public record ExecutionBudget(long seconds, long calls, long tokens) {
    /** 三档初始限制。轮次限制由 Agent 决定最后一轮是否发送工具。 */
    public static ExecutionBudget forLevel(Budget level) {
        return switch (level) {
            case QUICK -> new ExecutionBudget(600, 16, 64_000);
            // 按 Base64 后每四字符一个 Token 预估。标准档容纳单个 10 MB，复杂档容纳五个原件。
            case STANDARD -> new ExecutionBudget(1800, 48, 4_000_000);
            case COMPLEX -> new ExecutionBudget(3600, 96, 20_000_000);
        };
    }

    /** 派发前核对剩余额度，包括本次将发送的工具定义和原件。 */
    public void require(Consumption used, boolean tool, long input) {
        if (used.seconds() >= seconds) {
            throw new Exhausted("任务总耗时达到上限。");
        }
        if (tool && used.calls() >= calls) {
            throw new Exhausted("任务工具调用次数达到上限。");
        }
        if (used.tokens() >= tokens || input > tokens - used.tokens()) {
            throw new Exhausted("任务 Token 预算已用尽。");
        }
    }

    /** 携带可直接向用户展示的固定结束原因。 */
    public static final class Exhausted extends IllegalStateException {
        private Exhausted(String reason) {
            super(reason);
        }
    }
}
