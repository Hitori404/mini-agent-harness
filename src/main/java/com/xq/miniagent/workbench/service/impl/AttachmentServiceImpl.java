package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.MessageOptions;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.model.ModelFile;
import com.xq.miniagent.model.TokenCounter;
import com.xq.miniagent.sandbox.AnalysisSandbox;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.workbench.ModelVault;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import com.xq.miniagent.workbench.mapper.VersionMapper;
import com.xq.miniagent.workbench.mapper.VersionMapper.Version;
import com.xq.miniagent.workbench.service.AttachmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 暂存与下载不持有受理锁。受理时把按用户和会话核实的版本引用写入任务事务。 */
@Service
@RequiredArgsConstructor
public class AttachmentServiceImpl implements AttachmentService {
    private final VersionMapper versions;
    private final AnalysisSandbox sandbox;
    private final ModelMapper models;
    private final VersionStorage storage;
    private final ModelVault vault;
    private final CheckpointCodec codec;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public Target target() {
        ModelMapper.State current = models.current();
        if (ModelVault.STARTUP.equals(current.id())) {
            return new Target(vault.startup().model(), current.revision(), false, false, sandbox.enabled());
        }
        ModelMapper.Stored profile = models.find(current.id());
        return new Target(profile.model(), current.revision(), profile.images(), profile.files(), sandbox.enabled() && profile.tools());
    }

    /** {@inheritDoc} */
    @Override
    public Item upload(String caller, String name, InputStream body) {
        codec.checkContent(name);
        Version file = storage.save(name, body, null);
        try {
            versions.insert(caller, file);
            return item(file);
        } catch (RuntimeException failure) {
            storage.discard(file.id());
            throw failure;
        }
    }

    /** {@inheritDoc} 重复请求在进入本方法之前已找回。 */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void bind(String caller, String task, AgentRequest request) {
        MessageOptions options = request.options();
        if (options != null && options.python() && !target().python()) {
            throw new BusinessException(WorkbenchErrorCode.INPUT_UNSUPPORTED);
        }
        if (options == null || options.files().isEmpty()) {
            return;
        }
        Target target = target();
        if (!Objects.equals(options.modelRevision(), target.revision())) {
            throw new BusinessException(WorkbenchErrorCode.MODEL_CHANGED);
        }
        List<Version> selected = versions.lock(caller, options.files());
        if (selected.size() != options.files().size()) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        long tokens = TokenCounter.Estimate(request.message());
        for (Version file : selected) {
            if (!options.files().contains(file.id())
                    || file.session() != null && !file.session().equals(request.sessionId())) {
                throw new BusinessException(WorkbenchErrorCode.MISSING);
            }
            boolean image = storage.type(file.name()).startsWith("image/");
            if (image ? !target.images() : !target.files()) {
                throw new BusinessException(WorkbenchErrorCode.INPUT_UNSUPPORTED);
            }
            // 沿用模型适配层的 ASCII 估算口径，每三字节原件编码为四个字符。
            tokens += (file.size() + 2L) / 3;
            if (file.session() == null && versions.bind(file.id(), request.sessionId()) != 1) {
                throw new BusinessException(WorkbenchErrorCode.MISSING);
            }
            versions.link(task, file.id(), "INPUT", options.files().indexOf(file.id()));
        }
        if (tokens > models.find(models.current().id()).contextTokens()) {
            throw new BusinessException(WorkbenchErrorCode.INPUT_FULL);
        }
    }

    /** {@inheritDoc} */
    @Override
    public List<Item> list(String caller, String session) {
        Map<String, String> tasks = versions.outputs(caller, session).stream()
                .collect(Collectors.toMap(VersionMapper.Published::id, VersionMapper.Published::task));
        return versions.files(caller, session).stream()
                .map(file -> new Item(file.id(), file.name(), file.size(), tasks.get(file.id()))).toList();
    }

    private Item item(Version file) {
        return new Item(file.id(), file.name(), file.size(), null);
    }

    /** {@inheritDoc} */
    @Override
    public byte[] download(String caller, String session, String id) {
        Version selected = versions.files(caller, session).stream().filter(file -> file.id().equals(id)
                && file.session().equals(session)).findFirst()
                .orElseThrow(() -> new BusinessException(WorkbenchErrorCode.MISSING));
        return storage.read(selected);
    }

    /** {@inheritDoc} */
    @Override
    public List<ModelFile> inputs(String task, List<String> expected) {
        List<Version> files = versions.inputs(task);
        if (!files.stream().map(Version::id).toList().equals(expected)) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        return files.stream().map(file -> new ModelFile(file.id(), file.name(), storage.type(file.name()),
                storage.read(file))).toList();
    }
}
