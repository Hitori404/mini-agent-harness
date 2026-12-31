package com.xq.miniagent.workbench.service;

import com.xq.miniagent.tool.ToolExecutionContext;

import java.util.List;

/** 仅允许本条消息明确选择的原件，输出均创建新版本，不提供覆盖路径。 */
public interface AnalysisService {
    /** 代码、版本编号与输出名称均须完整展示给审阅者。 */
    record Request(String code, List<String> inputs, List<String> outputs) {
    }

    /** 核对本次可用输入、文件名与数量上限，失败不执行代码。 */
    Request validate(String arguments, List<String> allowed);

    /** 执行一次获准的分析，返回可核实的版本引用。 */
    String run(ToolExecutionContext context, String arguments);

    /** 截图或超长结果改用鉴权版本供本人下载，模型仅接收摘要与引用。 */
    String capture(ToolExecutionContext context, String arguments, String result, boolean screenshot);
}
