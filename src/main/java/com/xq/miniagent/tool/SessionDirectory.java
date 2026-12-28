package com.xq.miniagent.tool;

/** 为会话归属检查提供只读的目录探测能力，无需打开工作区或远端工具。 */
@FunctionalInterface
public interface SessionDirectory {

    /**
     * 按文件工具实际使用的目录规则检查已有会话，检查过程不得创建目录。
     *
     * @param sessionId 已校验的非空会话标识，区分大小写
     * @return 目录存在或无法确认其不存在时返回 true，防止已有文件被新调用者认领
     */
    boolean hasSessionDirectory(String sessionId);
}
