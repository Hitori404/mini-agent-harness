package com.xq.miniagent.workbench.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 个人记忆与手动计划，只接受本人显式编辑的文本。 */
public final class NotebookDTO {
    private NotebookDTO() {
    }

    /** 空关键词表示每次启用个人记忆都可匹配，关闭的条目不会参与新任务。 */
    public record Preference(@NotNull @Size(max = 80) String keyword, @NotBlank @Size(max = 500) String content,
                             boolean enabled) {
    }

    /** 勾选仅记录用户标记，不将其当作工具调用的成功凭证。 */
    public record Item(@NotBlank @Size(max = 240) String label, boolean checked) {
    }

    /** 计划项的数组顺序即展示顺序，允许清空。 */
    public record Plan(@NotNull @Size(max = 32) List<@NotNull @Valid Item> items) {
    }
}
