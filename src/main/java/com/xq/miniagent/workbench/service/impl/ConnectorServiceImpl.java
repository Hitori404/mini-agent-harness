package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.tool.McpSession;
import com.xq.miniagent.tool.ToolDefinition;
import com.xq.miniagent.workbench.ModelVault;
import com.xq.miniagent.workbench.dto.ConnectorDTO;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import com.xq.miniagent.workbench.mapper.ConnectorMapper;
import com.xq.miniagent.workbench.mapper.ConnectorMapper.Entry;
import com.xq.miniagent.workbench.service.ConnectorService;
import com.xq.miniagent.workbench.service.ModelService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 按服务编号和完整地址加密，禁用或修改服务会立即撤销旧版本。 */
@Service
@RequiredArgsConstructor
public class ConnectorServiceImpl implements ConnectorService {
    private final ConnectorMapper connectors;
    private final ModelService models;
    private final ModelVault vault;
    private final CheckpointCodec codec;
    private final ObjectMapper json;
    @Value("${agent.mcp-url:}")
    private String startup;

    /** {@inheritDoc} */
    @Override
    public List<View> list(String caller, boolean manage) {
        if (manage) {
            requireManager(caller);
        }
        List<View> views = new ArrayList<>();
        if (!manage && !startup.isBlank()) {
            views.add(new View(null, startupId(), "启动 MCP", "MCP", null, null, null, true, false));
        }
        for (Entry entry : connectors.list()) {
            if (manage || entry.enabled()) {
                views.add(view(entry, manage));
            }
        }
        return views;
    }

    private View view(Entry entry, boolean manage) {
        return new View(manage ? entry.id() : null, entry.revision(), entry.name(), entry.kind(),
                manage ? entry.endpoint() : null, manage ? entry.timeoutMs() : null,
                manage ? names(entry) : null, entry.enabled(), manage && entry.encryptedKey() != null);
    }

    private List<String> names(Entry entry) {
        return List.of(json.readValue(entry.allowedNames(), String[].class));
    }

    private String startupId() {
        return "startup_" + ModelVault.hash(startup);
    }

    private void requireManager(String caller) {
        if (!models.canManage(caller)) {
            throw new BusinessException(WorkbenchErrorCode.FORBIDDEN);
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public View save(String caller, String id, ConnectorDTO dto) {
        requireManager(caller);
        URI uri = URI.create(dto.endpoint());
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !Set.of("http", "https").contains(uri.getScheme())
                || dto.allowed().size() != Set.copyOf(dto.allowed()).size()) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        String key = dto.apiKey();
        if (key != null && !key.isBlank() && !key.matches("[!-~]{1,4096}")) {
            throw new BusinessException(WorkbenchErrorCode.KEY);
        }
        Entry old = id == null ? null : connectors.lock(id);
        if (id != null && (old == null || !old.id().equals(id))) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        String service = id == null ? UUID.randomUUID().toString() : id;
        String display = dto.name() + "\n" + dto.endpoint() + "\n" + json.writeValueAsString(dto.allowed());
        codec.checkContent(display);
        String encrypted = secret(service, old, dto, display);
        Entry saved = new Entry(service, UUID.randomUUID().toString(), dto.name(), dto.kind(), dto.endpoint(),
                encrypted, dto.timeoutMs(), json.writeValueAsString(dto.allowed()), dto.enabled());
        connectors.save(saved);
        return view(saved, true);
    }

    private String secret(String id, Entry old, ConnectorDTO dto, String display) {
        if (dto.apiKey() == null || dto.apiKey().isBlank()) {
            if (old != null && old.endpoint().equals(dto.endpoint())) {
                return old.encryptedKey();
            }
            if (old != null && old.encryptedKey() != null) {
                throw new BusinessException(WorkbenchErrorCode.KEY);
            }
            return null;
        }
        if (display.contains(dto.apiKey())) {
            throw new BusinessException(WorkbenchErrorCode.KEY);
        }
        codec.checkContent(dto.apiKey());
        return vault.encrypt(id, dto.endpoint(), dto.apiKey());
    }

    /** {@inheritDoc} */
    @Override
    public boolean allowed(String revision) {
        if (startupId().equals(revision)) {
            return !startup.isBlank();
        }
        Entry entry = connectors.byRevision(revision);
        return entry != null && entry.revision().equals(revision) && entry.enabled();
    }

    /** {@inheritDoc} */
    @Override
    public Access open(String revision) {
        if (!startup.isBlank() && startupId().equals(revision)) {
            return new Access("MCP", null, new McpSession(startup, json, null, 15000, revision));
        }
        Entry entry = connectors.byRevision(revision);
        if (entry == null || !entry.enabled() || !revision.equals(entry.revision())) {
            throw new BusinessException(WorkbenchErrorCode.FORBIDDEN);
        }
        String key = entry.encryptedKey() == null ? null
                : vault.decrypt(entry.id(), entry.endpoint(), entry.encryptedKey());
        return new Access(entry.kind(), names(entry),
                new McpSession(entry.endpoint(), json, key, entry.timeoutMs(), revision));
    }

    /** {@inheritDoc} */
    @Override
    public List<String> test(String caller, String revision) {
        requireManager(caller);
        try (Access access = open(revision)) {
            List<String> names = access.session().listTools().stream().map(ToolDefinition::name).toList();
            codec.checkContent(json.writeValueAsString(names));
            return names;
        }
    }
}
