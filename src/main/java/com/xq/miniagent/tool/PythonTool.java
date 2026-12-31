package com.xq.miniagent.tool;

import com.xq.miniagent.workbench.service.AnalysisService;

/** 不接受任意命令或路径。只有调度器登记的获批尝试能进入一次性离线沙箱。 */
record PythonTool(AnalysisService analysis) implements Tool {
    /** {@inheritDoc} */
    @Override
    public ToolDefinition Definition() {
        return new ToolDefinition("execute_python",
                "离线 Python 分析。inputs 为原件版本号数组，代码中 inputs[版本号] 是 Path。"
                        + "outputs 为工作目录内拟新建的文件名数组，须与产物完全相同。支持 pandas、NumPy、Matplotlib、"
                        + "openpyxl、python-docx、pypdf、ReportLab、Pillow、Noto Sans CJK JP。禁止安装或联网。",
                """
                {"type":"object","required":["code","inputs","outputs"],"additionalProperties":false,
                 "properties":{"code":{"type":"string","minLength":1,"maxLength":32768},
                  "inputs":{"type":"array","items":{"type":"string"}},
                  "outputs":{"type":"array","items":{"type":"string"}}}}
                """);
    }

    /** {@inheritDoc} */
    @Override
    public String Execute(String argumentsJson) {
        throw new ToolFailure("缺少获批的分析尝试");
    }

    /** {@inheritDoc} */
    @Override
    public String Execute(String argumentsJson, ToolExecutionContext context) {
        return analysis.run(context, argumentsJson);
    }
}
