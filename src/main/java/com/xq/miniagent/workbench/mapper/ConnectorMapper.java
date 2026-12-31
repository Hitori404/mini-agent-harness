package com.xq.miniagent.workbench.mapper;

import java.util.List;

/** 服务配置和版本，任何更新都不得沿用旧版本授权。 */
public interface ConnectorMapper {
    /** 配置名称、协议、地址、密文、超时毫秒数、原名白名单与启用状态。 */
    record Entry(String id, String revision, String name, String kind, String endpoint, String encryptedKey,
                 int timeoutMs, String allowedNames, boolean enabled) {
    }

    /** 所有配置，供管理及受保护值校验。 */
    List<Entry> list();

    /** 按本次选中的版本读取，配置已变更时找不到旧版本。 */
    Entry byRevision(String revision);

    /** 串行化同一服务的管理操作。 */
    Entry lock(String id);

    /** 仅按不可变编号保存服务。 */
    int save(Entry entry);
}
