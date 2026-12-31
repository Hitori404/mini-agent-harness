package com.xq.miniagent.task.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.task.entity.ApprovalEntity;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Set;

/** 在归属、队列和任务锁内改变审批记录。申请与工具尝试分开保存。 */
public interface ApprovalMapper extends BaseMapper<ApprovalEntity> {
    /** 派发前以数据库时钟再次复核批准的有效期。 */
    boolean valid(String approvalId);


    /** 只为新任务保存受理时的开关与归属。 */
    int bind(@Param("taskId") String taskId, @Param("caller") String caller, @Param("enabled") boolean enabled,
             @Param("timeoutMicros") long timeoutMicros);

    /** 按任务和所有者查询，不读取其他会话的申请。编号为空时按申请顺序返回全部历史。 */
    List<ApprovalEntity> listOwned(@Param("taskId") String taskId, @Param("owner") String owner,
                                   @Param("id") String id);

    /** 只在已锁定任务行后读取最新一次申请，没有申请时为空。 */
    ApprovalEntity latest(@Param("taskId") String taskId);

    /** 使用同一数据库时间保存申请和截止时间，返回受影响行数。 */
    int request(@Param("state") RunState state, @Param("id") String id, @Param("summary") String summary,
                @Param("fingerprint") String fingerprint, @Param("toolName") String toolName);

    /** 保留原决定并另记失效原因，禁止复用过时的申请。 */
    int invalidate(@Param("id") String id, @Param("reason") String reason);

    /** 截止时间以持锁后的数据库时间为准，已过期的申请不能被决定或取消。 */
    int settle(@Param("id") String id, @Param("status") String status, @Param("decision") String decision,
               @Param("caller") String caller, @Param("reason") String reason);

    /** 按原任务状态条件转移，返回受影响行数。 */
    int transition(@Param("taskId") String taskId, @Param("before") String before,
                   @Param("after") String after, @Param("error") String error);

    /** 到期或原所有者失权的队首候选，更新时必须持锁复核。 */
    List<String> listDue(@Param("owners") Set<String> owners);
}
