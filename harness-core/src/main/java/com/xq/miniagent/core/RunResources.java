package com.xq.miniagent.core;

import com.xq.miniagent.core.tool.Tool;

import java.util.List;

/** 一次任务的技能和工具。实现负责释放关联连接，清理失败时保留任务结果。 */
public interface RunResources extends AutoCloseable {

    /** 返回当前技能的说明，未指定时返回空文本。 */
    String SkillText();

    /** 返回已绑定当前会话的全部本地和远端工具。 */
    List<Tool> Tools();

    /** 释放本次任务使用的资源。 */
    @Override
    void close();
}
