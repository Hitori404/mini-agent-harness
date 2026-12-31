package com.xq.miniagent.workbench.service;

import com.xq.miniagent.workbench.dto.ProfileDTO;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Destination;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Profile;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Settings;

/** 单实例的共享模型管理，操作权限仅由部署时指定的个人编号授予。 */
public interface ModelService {
    /** 仅用于决定是否展示管理入口。 */
    boolean canManage(String caller);

    /** 获取配置和全局只读状态，未授权抛出权限错误。 */
    Settings settings(String caller);

    /** 空编号表示新增，否则编辑已保存的配置。全库有非终态任务时抛出冲突。 */
    Profile save(String caller, String id, ProfileDTO request);

    /** 全部会话空闲时切换当前配置；未授权、未知配置或忙时拒绝。 */
    void activate(String caller, String id);

    /** 只读检查本人会话是否需要确认目标，不授予续聊权限。 */
    Destination destination(String caller, String sessionId);

    /** 受理事务的第一条数据库操作，持有共享锁至提交，防止跨窗口切换。 */
    void lockForSubmission();

    /** 仅对已验证归属且非重复的提交复核归档和目标，成功后与任务一同保存授权。 */
    void accept(String caller, String sessionId, String confirmation);
}
