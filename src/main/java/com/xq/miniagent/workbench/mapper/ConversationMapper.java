package com.xq.miniagent.workbench.mapper;

import com.xq.miniagent.workbench.dto.SessionEditDTO;
import com.xq.miniagent.workbench.vo.WorkspaceVO;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Hit;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Session;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 本人会话的只读投影及由归属行保护的会话偏好。 */
public interface ConversationMapper {

    /** 返回按置顶和最近活动降序排列的会话。 */
    List<Session> sessions(String caller);

    /** 在本人可见的提问和回答中按字面子串搜索，不解释 SQL 通配符。 */
    List<Hit> search(@Param("caller") String caller, @Param("query") String query);

    /** 带归属条件查询已提交的记忆和会话状态，无权查看时为空。 */
    Detail detail(@Param("id") String id, @Param("caller") String caller);

    /** 已持有会话归属锁时判断是否还有未结束的任务。 */
    boolean unfinished(String id);

    /** 对一页已授权任务统一读取是否曾尝试有副作用的操作及是否已领取。 */
    List<Flags> flags(@Param("ids") List<String> ids);

    /** 仅对当前页已鉴权的任务批量投影说明和工具卡片，不查询具体参数。 */
    List<WorkspaceVO.Activity> activity(@Param("ids") List<String> ids);

    /** 已持有归属锁时更新非空字段，保留续聊目标。 */
    int edit(@Param("id") String id, @Param("edit") SessionEditDTO edit);

    /** 在新任务受理事务内保存目标摘要。 */
    int remember(@Param("id") String id, @Param("hash") String hash);

    /** 只读取已提交的摘要、长期记忆、归档标志、上次服务摘要及是否已有会话数据。 */
    record Detail(String summary, String longMemory, boolean archived, String endpointHash, boolean existing) {
    }

    /** 任务是否已经启动及是否包含写文件或远端工具。 */
    record Flags(String taskId, boolean started, boolean risky) {
    }
}
