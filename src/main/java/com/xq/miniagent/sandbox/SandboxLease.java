package com.xq.miniagent.sandbox;

import com.xq.miniagent.tool.ToolExecutionContext;

/** 一次已领取任务的三种固定操作。关闭后不得再执行或发布文件。 */
public interface SandboxLease extends AutoCloseable {
    /** 将已确认的 UTF-8 文本送入本次独立目录，返回容器实际读取的文本。 */
    String read(String confirmed);

    /** 在容器暂存 UTF-8 文本并返回读回的版本，不直接修改宿主文件。 */
    String write(String content);

    /** 返回容器按应用时区计算的带偏移量时间。 */
    String currentTime();

    /** 在复核绑定、归属和当前尝试后运行一次原子替换，无法确认时抛出异常。 */
    void commit(ToolExecutionContext context, String arguments, Runnable replace);

    /** 结束本次授权，清理失败的实例不再交给下一项任务。 */
    @Override
    void close();
}
