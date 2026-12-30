package com.xq.miniagent.sandbox.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.xq.miniagent.sandbox.entity.SandboxBinding;
import com.xq.miniagent.tool.ToolExecutionContext;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/** 所有变更用创建标识定位，旧实例的异步结果不能修改新绑定。 */
public interface SandboxBindingMapper extends BaseMapper<SandboxBinding> {

    /** 只在当前状态仍匹配时推进绑定并保存远端编号，返回影响行数。 */
    int transition(@Param("binding") SandboxBinding binding, @Param("next") SandboxBinding.State next);

    /** 清除已确认无法执行的原绑定，返回影响行数。 */
    int forget(@Param("ticket") String ticket);

    /** 仅记录本次成功原子替换对应的任务与尝试，返回影响行数。 */
    int recordWrite(@Param("ticket") String ticket, @Param("attempt") ToolExecutionContext attempt);

    /** 持有队列锁后以数据库当前时间核实空闲毫秒数，队列非空一律返回否。 */
    boolean isIdle(@Param("sessionId") String sessionId, @Param("idleMillis") long idleMillis);

    /** 锁定当前绑定，与队首和步骤尝试一同保护最终发布。 */
    SandboxBinding lockBinding(@Param("sessionId") String sessionId);

    /** 筛选有队首、已到空闲上限或等待停用的会话。真正回收前仍要加锁核实。 */
    List<String> listSessions(@Param("idleMillis") long idleMillis);
}
