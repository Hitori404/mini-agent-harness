package com.xq.miniagent.workbench.service;

import com.xq.miniagent.workbench.dto.SessionEditDTO;
import com.xq.miniagent.workbench.vo.WorkspaceVO;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Conversation;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Hit;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Session;

import java.util.List;

/** 个人工作台只读查询和会话整理。调用者必须来自个人凭据校验结果。 */
public interface ConversationService {

    /** 返回可用能力和技能名称，不包含技能内容。 */
    WorkspaceVO workspace(String caller);

    /** 返回本人会话，含已归档记录。 */
    List<Session> sessions(String caller);

    /** 按字面片段搜索本人标题和对话，返回最多 100 条命中。 */
    List<Hit> search(String caller, String query);

    /** 读取指定序号后的本人任务及当前已提交记忆，无权访问抛出不存在错误。 */
    Conversation conversation(String caller, String id, long after);

    /** 修改本人会话的显示属性，仍有未结束任务时归档抛出冲突。 */
    void edit(String caller, String id, SessionEditDTO edit);
}
