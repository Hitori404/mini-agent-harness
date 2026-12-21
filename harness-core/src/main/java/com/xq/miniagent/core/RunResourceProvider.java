package com.xq.miniagent.core;

/** 按任务准备技能和工具，创建途中失败时由提供者释放已打开的资源。 */
public interface RunResourceProvider {

    /**
     * 为当前任务打开资源。
     * @param sessionId 当前会话标识
     * @param skill 可选的技能名称
     * @return 只供本次任务使用的资源，调用者在退出时关闭
     */
    RunResources Open(String sessionId, String skill);
}
