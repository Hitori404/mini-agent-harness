package com.xq.miniagent.task.vo;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

/**
 * 只在单项待批详情中返回，文件字段和远端字段按工具类型互斥。
 * @param path 会话相对路径
 * @param original 原文，新建时为空
 * @param content 拟写入的完整文本
 * @param diff 覆盖时删除和新增的行
 * @param originalName 远端原名
 * @param description 工具用途
 * @param arguments 过滤认证字段后的参数
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApprovalPreviewVO(String path, String original, String content, String diff,
                                String originalName, String description, JsonNode arguments) {
}
