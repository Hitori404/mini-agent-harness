package com.xq.miniagent.agent;

import com.xq.miniagent.tool.ToolRegistry;

/** 只绑定一个任务。每次保存成功后才允许执行下一项操作。 */
public interface CheckpointStore {

    /** 返回最后已提交的现场，新任务返回 null。 */
    RunState Load();

    /** 原子保存调用前或调用后的完整现场 state，失败时抛出异常。 */
    void Save(RunState state);

    /** 登记工具前提供本次实际绑定的目录。默认沿用直接调用和独立执行器原有的保存契约。 */
    default void beginTool(RunState state, ToolRegistry tools) {
        Save(state);
    }
}
