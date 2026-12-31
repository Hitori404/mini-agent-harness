package com.xq.miniagent.workbench.mapper;

import com.xq.miniagent.workbench.dto.NotebookDTO.Preference;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 个人条目使用调用者约束，召回仅针对已领取的当前队首。 */
public interface NotebookMapper {
    /** 编号、字面关键词、偏好正文及启用状态。 */
    record Entry(String id, String keyword, String content, boolean enabled) {
    }

    /** 查询本人已保存的条目。 */
    List<Entry> list(String caller);

    /** 仅返回队首用户本次选择的匹配条目。 */
    List<String> recall(String session);

    /** 新增个人记忆，由服务端生成编号。 */
    int add(@Param("caller") String caller, @Param("id") String id, @Param("item") Preference item);

    /** 修改本人的一条偏好。 */
    int edit(@Param("caller") String caller, @Param("id") String id, @Param("item") Preference item);

    /** 只删除本人明确选择的条目。 */
    int remove(@Param("caller") String caller, @Param("id") String id);

    /** 读取已鉴权任务的进展。 */
    String plan(String task);

    /** 任务维度原子替换进展，不操作调度队列。 */
    int savePlan(@Param("task") String task, @Param("items") String items);
}
