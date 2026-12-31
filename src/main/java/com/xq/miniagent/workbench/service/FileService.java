package com.xq.miniagent.workbench.service;

import com.xq.miniagent.tool.ExampleRunResourceProvider.FileHit;

import java.util.List;

/** 本人会话文本视图，不接受宿主路径。 */
public interface FileService {
    /** 按行查找，空查询列出相对路径。无权查看时隐藏会话。 */
    List<FileHit> find(String caller, String session, String query);

    /** 返回 UTF-8 普通文件，拒绝链接、路径越界或不安全内容。 */
    String read(String caller, String session, String path);
}
