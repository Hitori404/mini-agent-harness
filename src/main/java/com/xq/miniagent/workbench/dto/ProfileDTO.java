package com.xq.miniagent.workbench.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 显示名、完整模型地址、模型标识、输入 Token 容量和写入用密钥。
 * streaming、tools、images、files 分别声明流式、工具、图片、通用文件能力。缺省保留原配置。
 * 同一地址编辑时可留空密钥，创建或改变地址必须重新提供。
 */
public record ProfileDTO(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 2048) String url,
                         @NotBlank @Size(max = 256) String model, @Min(1024) int contextTokens,
                         @Size(max = 4096) String apiKey,
                         Boolean streaming, Boolean tools, Boolean images, Boolean files) {

    /** 禁止校验或诊断工具通过对象字符串输出任何输入字段。 */
    @Override
    public String toString() {
        return "模型配置请求";
    }
}
