package com.xq.miniagent.task.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 同步执行和异步受理使用相同的请求体。凭据、幂等键和请求编号由 HTTP 边界单独提供。
 * @param sessionId 区分大小写的会话编号，限 1 至 64 位字母、数字、下划线或连字符
 * @param message 非空白的用户消息
 * @param skill 可选的技能目录名
 * @param modelConfirmation 可选的本次服务地址确认值，不写入任务请求或检查点
 */
public record TaskCreateDTO(@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String sessionId,
                            @NotBlank String message, String skill,
                            @Pattern(regexp = "[a-f0-9]{64}") String modelConfirmation) {
    /** 兼容不携带续聊确认的原有 Java 调用。 */
    public TaskCreateDTO(String sessionId, String message, String skill) {
        this(sessionId, message, skill, null);
    }
}
