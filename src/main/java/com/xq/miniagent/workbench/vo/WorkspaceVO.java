package com.xq.miniagent.workbench.vo;

import com.xq.miniagent.agent.MessageOptions;
import com.xq.miniagent.task.vo.TaskVO;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 工作台初始化只提供调用者编号、能否管理模型、可用技能名称及核实功能是否开启。
 * 不返回个人、模型、核实凭据或技能正文。
 */
public record WorkspaceVO(String caller, boolean manageModels, List<String> skills, boolean resolutionEnabled) {

    /** 本人会话，activeAt 为最后任务活动的数据库时间，pending 为未结束数，attention 为待人工处理的状态。 */
    public record Session(String sessionId, String title, boolean pinned, boolean archived, LocalDateTime activeAt,
                          long pending, String attention) {
    }

    /** taskId 为空表示标题命中，非空定位到对应的提问或回答。 */
    public record Hit(String sessionId, String taskId, String excerpt) {
    }

    /** 模型前言或工具的安全摘要，耗时为毫秒，未完成时为空。 */
    public record Activity(String taskId, String note, String tool, String status, Long durationMs) {
    }

    /** 原提问和可选技能与任务一一对应。risky 标记可能产生外部影响，cancellable 仅供展示。 */
    public record Message(String message, String skill, TaskVO task, boolean risky, boolean cancellable,
                          List<Activity> activity, MessageOptions options) {
    }

    /** 按受理序号分页，summary 和 longMemory 只反映已提交的记忆，hasMore 表示尚有后页。 */
    public record Conversation(String summary, String longMemory, List<Message> messages, boolean hasMore) {
    }

    /** 模型清单，busy 包含其他身份的未结束任务，清单中不含任务信息。 */
    public record Settings(String activeId, boolean busy, List<Profile> profiles) {
    }

    /** 配置标识、显示名、服务地址、模型标识、输入 Token 容量、是否配置密钥以及流式、工具、图片和文件能力。 */
    public record Profile(String id, String name, String url, String model, int contextTokens, boolean configured,
                          boolean streaming, boolean tools, boolean images, boolean files) {
    }

    /** 仅需要确认时提供目标地址与绑定当前会话、调用者和服务版本的确认值。 */
    public record Destination(boolean required, String url, String confirmation) {
    }
}
