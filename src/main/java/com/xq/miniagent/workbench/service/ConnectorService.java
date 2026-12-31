package com.xq.miniagent.workbench.service;

import com.xq.miniagent.tool.McpSession;
import com.xq.miniagent.workbench.dto.ConnectorDTO;

import java.util.List;

/** 版本化的外部服务目录，连接测试仅列出工具。 */
public interface ConnectorService {
    /** 普通用户只看启用项的名称、类型和授权版本，其余配置只允许管理者读取。 */
    record View(String id, String revision, String name, String kind, String endpoint,
                Integer timeoutMs, List<String> allowed, boolean enabled, boolean configured) {
    }

    /** 仅初始化和目录发现，调用方必须关闭返回的会话。 */
    record Access(String kind, List<String> names, McpSession session) implements AutoCloseable {
        /** 只释放当前服务的独立会话。 */
        @Override
        public void close() {
            session.close();
        }
    }

    /** 返回本人可见的配置投影。 */
    List<View> list(String caller, boolean manage);

    /** 管理员修改配置会使已发出的版本号失效。 */
    View save(String caller, String id, ConnectorDTO dto);

    /** 仅管理者可测试，绝不执行工具。 */
    List<String> test(String caller, String revision);

    /** 检查所选服务仍可用，不发起发现请求。 */
    boolean allowed(String revision);

    /** 仅对任务选择的有效版本打开短期会话，撤权后拒绝。 */
    Access open(String revision);
}
