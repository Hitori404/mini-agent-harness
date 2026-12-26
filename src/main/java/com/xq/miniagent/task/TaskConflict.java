package com.xq.miniagent.task;

/** 请求与原任务内容或当前状态冲突。 */
public class TaskConflict extends RuntimeException {

    /** 保存可以告知调用方的原因 message。 */
    public TaskConflict(String message) {
        super(message);
    }
}
