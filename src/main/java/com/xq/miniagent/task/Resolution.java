package com.xq.miniagent.task;

/** 人工处理决定 decision、理由 reason、补录正文 result 和允许重试的三个事实声明。 */
public record Resolution(Decision decision, String reason, String result, Boolean notExecuted,
                         Boolean executionStopped, Boolean safeToRetry) {

    /** 补录成功、允许重试或终止任务。 */
    public enum Decision { CONFIRM, RETRY, TERMINATE }

    /** 处理人必须给出依据，只有确认原操作未执行且已停止时才可批准重试。 */
    public void Validate() {
        if (decision == null || reason == null || reason.isBlank() || reason.length() > 2048) {
            throw new IllegalArgumentException("需要核实决定和理由。");
        }
        if (decision == Decision.CONFIRM && result == null) {
            throw new IllegalArgumentException("缺少已核实的工具结果。");
        }
        if (decision == Decision.RETRY && !(Boolean.TRUE.equals(notExecuted)
                && Boolean.TRUE.equals(executionStopped) && Boolean.TRUE.equals(safeToRetry))) {
            throw new IllegalArgumentException("尚未确认可以安全重试。");
        }
    }
}
