package com.xq.miniagent.workbench.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 非空的标题或消息片段，通过正文传输，避免查询内容进入 URL。 */
public record SearchDTO(@NotBlank @Size(max = 256) String query) {
}
