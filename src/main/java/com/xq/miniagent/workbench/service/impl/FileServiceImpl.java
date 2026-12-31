package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.tool.ExampleRunResourceProvider;
import com.xq.miniagent.tool.ExampleRunResourceProvider.FileHit;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import com.xq.miniagent.workbench.mapper.ConversationMapper;
import com.xq.miniagent.workbench.service.FileService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** 统一归属与安全检查，数据库查询结束后才访问工作区。 */
@Service
@RequiredArgsConstructor
public class FileServiceImpl implements FileService {
    private final ExampleRunResourceProvider resources;
    private final ConversationMapper conversations;
    private final CheckpointCodec codec;

    /** {@inheritDoc} */
    @Override
    public List<FileHit> find(String caller, String session, String query) {
        requireOwner(caller, session);
        List<FileHit> hits = resources.find(session, query);
        codec.checkContent(hits.toString());
        return hits;
    }

    /** {@inheritDoc} */
    @Override
    public String read(String caller, String session, String path) {
        requireOwner(caller, session);
        String body = resources.text(session, path);
        codec.checkContent(body);
        return body;
    }

    private void requireOwner(String caller, String session) {
        if (!session.matches("[a-zA-Z0-9_-]{1,64}") || conversations.detail(session, caller) == null) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
    }
}
