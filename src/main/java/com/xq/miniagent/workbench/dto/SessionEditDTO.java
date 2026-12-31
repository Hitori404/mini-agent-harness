package com.xq.miniagent.workbench.dto;

import jakarta.validation.constraints.Size;

/** 只允许修改标题、置顶和归档标志，空值表示保留原值。 */
public record SessionEditDTO(@Size(max = 120) String title, Boolean pinned, Boolean archived) {
}
