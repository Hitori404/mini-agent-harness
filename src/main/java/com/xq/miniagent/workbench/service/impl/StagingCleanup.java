package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.workbench.mapper.VersionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 先以数据库时钟标记已过期的未绑定文件，释放行锁后清理磁盘。失败可重试。 */
@Component
@RequiredArgsConstructor
@Slf4j
final class StagingCleanup {
    private final VersionMapper versions;
    private final VersionStorage storage;

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    void clear() {
        for (String id : versions.due()) {
            if (versions.expire(id) == 1) {
                try {
                    storage.discard(id);
                    versions.remove(id);
                } catch (IllegalStateException failure) {
                    log.warn("附件暂存清理失败，将在下轮重试");
                }
            }
        }
    }
}
