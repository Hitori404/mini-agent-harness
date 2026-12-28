package com.xq.miniagent.task.mapper;

import com.xq.miniagent.agent.RunState;

/**
 * 唯一定位一次外部调用的尝试，防止迟到的结果修改下一次尝试。
 *
 * @param taskId 所属任务编号
 * @param stepNo 任务内步骤编号，从 1 开始
 * @param attemptNo 同一步骤的尝试编号，从 1 开始
 */
public record StepAttempt(String taskId, int stepNo, int attemptNo) {

    /** 从调用前已登记的现场提取唯一键，不带入模型输入和工具参数。 */
    public static StepAttempt of(RunState state) {
        return new StepAttempt(state.taskId(), state.step(), state.attempt());
    }
}
