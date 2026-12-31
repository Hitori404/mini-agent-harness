package com.xq.miniagent.workbench.service;

import com.xq.miniagent.workbench.dto.NotebookDTO.Plan;
import com.xq.miniagent.workbench.dto.NotebookDTO.Preference;
import com.xq.miniagent.workbench.mapper.NotebookMapper.Entry;

import java.util.List;

/** 本人维护个人偏好和任务进展，均不派发操作。 */
public interface NotebookService {
    /** 列出本人记忆。 */
    List<Entry> list(String caller);

    /** 编号为空时新增，否则仅修改本人条目。 */
    String save(String caller, String id, Preference preference);

    /** 删除本人指定条目，无权时返回未找到。 */
    void remove(String caller, String id);

    /** 查询本人任务的手动计划，缺省为空列表。 */
    Plan plan(String caller, String task);

    /** 调整计划项顺序、文本和人工进展。 */
    void update(String caller, String task, Plan plan);
}
