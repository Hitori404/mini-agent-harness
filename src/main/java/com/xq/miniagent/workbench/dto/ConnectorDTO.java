package com.xq.miniagent.workbench.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 名称、协议类型、端点、可选独立密钥、毫秒超时、允许调用的工具原名及启用状态。
 * 不接受客户端提供的身份、版本或免审授权。
 */
public record ConnectorDTO(@NotBlank @Size(max = 80) String name,
                           @NotNull @Pattern(regexp = "MCP|EXA|BROWSER") String kind,
                           @NotBlank @Size(max = 2048) String endpoint, @Size(max = 4096) String apiKey,
                           @Min(500) @Max(60000) int timeoutMs,
                           @NotNull @Size(max = 128) List<@NotBlank @Size(max = 128) String> allowed,
                           boolean enabled) {
    /** 禁止输出连接配置。 */
    @Override
    public String toString() {
        return "服务配置";
    }
}
