package com.xq.miniagent.workbench.mapper;

import com.xq.miniagent.tool.ToolExecutionContext;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 附件版本和有序任务引用，清理和受理竞争同一个版本行。 */
public interface VersionMapper {
    /** 版本号、展示名、原始字节数、完整性校验值和已绑定会话，暂存时会话为空。 */
    record Version(String id, String name, int size, String digest, String session) {
    }

    /** 保存已完整落盘的不可变文件。 */
    int insert(@Param("caller") String caller, @Param("file") Version file);

    /** 带上传者及有效期条件按固定顺序锁定版本，避免逆序提交形成环。 */
    List<Version> lock(@Param("caller") String caller, @Param("ids") List<String> ids);

    /** 将暂存文件绑定到当前会话。 */
    int bind(@Param("id") String id, @Param("session") String session);

    /** 同一版本可以被同会话的多条任务引用。 */
    int link(@Param("task") String task, @Param("id") String id, @Param("purpose") String purpose,
             @Param("position") int position);

    /** 按已受理的顺序取本任务可用版本。 */
    List<Version> inputs(String task);

    /** 需同时符合会话与文件归属。 */
    List<Version> files(@Param("caller") String caller, @Param("session") String session);

    /** 返回已发布的成果编号及原操作信息。 */
    List<Published> outputs(@Param("caller") String caller, @Param("session") String session);

    /** 成果对应的任务与版本。 */
    record Published(String task, String id) {
    }

    /** 回执包含确认后的版本列表，不包含原件字节。 */
    int publish(@Param("context") ToolExecutionContext context,
                @Param("receipt") String receipt);

    /** 恢复执行时只接受本次操作的回执。 */
    String receipt(ToolExecutionContext context);

    /** 收集过期候选，不持有数据库锁进行磁盘操作。 */
    List<String> due();

    /** 仅在当前仍未绑定且已过期时标记，禁止并发认领。 */
    int expire(String id);

    /** 磁盘删除成功后仅清理已过期的暂存记录。 */
    int remove(String id);
}
