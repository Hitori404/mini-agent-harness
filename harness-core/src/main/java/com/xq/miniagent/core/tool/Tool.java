package com.xq.miniagent.core.tool;

/** 一项可登记的操作，由实现解释参数和执行具体动作。 */
public interface Tool {

    /** 返回本工具可供模型使用的名称、用途和参数定义。 */
    ToolDefinition Definition();

    /** 校验 argumentsJson 并返回执行结果。参数或执行错误应提供可安全反馈给模型的提示。 */
    String Execute(String argumentsJson);
}
