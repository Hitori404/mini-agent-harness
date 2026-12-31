package com.xq.miniagent.task.service;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.dto.ApprovalDecisionDTO;
import com.xq.miniagent.task.vo.ApprovalVO;
import com.xq.miniagent.tool.ToolRegistry;

import java.util.List;

/** 受理时固定的逐次审批策略。工具授权不改变事后核实的独立权限。 */
public interface ApprovalService {

    /** 仅对已启用审批的工具调用核对实际绑定和原文。返回 true 时已登记尝试，否则必须结束本次执行。 */
    boolean beginTool(TaskRecord task, RunState state, ToolRegistry tools);

    /** 返回当前所有者的历史摘要，任务不存在或失权时返回未找到错误。 */
    List<ApprovalVO> list(String taskId, String caller);

    /** 仅向所有者返回本次申请，内容仍匹配的待批项附带完整可展示预览。 */
    ApprovalVO get(String taskId, String id, String caller);

    /** 决定只在截止时间前生效一次，批准后返回原任务，重复、迟到或失效时报告冲突。 */
    TaskRecord decide(String taskId, String id, String caller, ApprovalDecisionDTO request);

    /** 取消待批任务并交接队首，不撤销已经完成的其他步骤。 */
    TaskRecord cancel(TaskRecord task, String caller);

    /** 扫描并逐项锁定到期和失权的队首，重复扫描不会延长时限或重复交接。 */
    void expireDue();
}
