package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.workbench.ModelVault;
import com.xq.miniagent.workbench.convert.WorkbenchConverter;
import com.xq.miniagent.workbench.dto.ProfileDTO;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import com.xq.miniagent.workbench.mapper.ConversationMapper;
import com.xq.miniagent.workbench.mapper.ConversationMapper.Detail;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import com.xq.miniagent.workbench.mapper.ModelMapper.State;
import com.xq.miniagent.workbench.mapper.ModelMapper.Stored;
import com.xq.miniagent.workbench.service.ModelService;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Destination;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Profile;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Settings;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.xq.miniagent.workbench.ModelVault.hash;

/** 使用数据库同一行协调任务受理、目标确认和模型变更，不在锁内访问模型或工具。 */
@Service
@RequiredArgsConstructor
public class ModelServiceImpl implements ModelService {
    private final ModelMapper models;
    private final ConversationMapper conversations;
    private final ModelVault vault;
    private final WorkbenchConverter converter;
    private final CallerCredentials credentials;
    private final ObjectMapper json;
    @Value("${agent.workbench.owner:}")
    private String owner;
    @Value("${agent.admin-key:}")
    private String admin;
    @Value("${agent.workbench.key:}")
    private String encryptionKey;

    /** {@inheritDoc} */
    @Override
    public boolean canManage(String caller) {
        return !owner.isBlank() && owner.equals(caller) && vault.enabled();
    }

    private void authorize(String caller) {
        if (!canManage(caller)) {
            throw new BusinessException(WorkbenchErrorCode.FORBIDDEN);
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public Settings settings(String caller) {
        authorize(caller);
        List<Profile> profiles = new ArrayList<>();
        Profile initial = vault.startup();
        if (!initial.url().isBlank() && isSafeAddress(initial.url())) {
            profiles.add(initial);
        }
        models.profiles().stream().map(converter::toProfile).forEach(profiles::add);
        return new Settings(models.current().id(), models.busy(), profiles);
    }

    /** {@inheritDoc} 活跃配置的编辑也会使尚未提交的旧确认失效。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Profile save(String caller, String id, ProfileDTO request) {
        State current = lockIdle(caller);
        if (!isSafeAddress(request.url())) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        Stored previous = id == null ? null : get(id);
        String profileId = id == null ? UUID.randomUUID().toString() : id;
        String secret = resolveSecret(previous, request);
        List<String> secrets = new ArrayList<>(vault.secrets());
        secrets.addAll(List.of(secret, admin, encryptionKey));
        credentials.checkContent(request.name() + "\n" + request.url() + "\n" + request.model(), json, secrets);
        String encrypted = vault.encrypt(profileId, request.url(), secret);
        Stored saved = converter.toStored(request, profileId, encrypted, previous);
        models.save(saved);
        models.saveCapabilities(saved);
        if (profileId.equals(current.id())) {
            models.activate(profileId);
        }
        return converter.toProfile(saved);
    }

    /** 不可把旧密钥随 URL 编辑带去新服务，即使通过新建另一套配置也要复核。 */
    private String resolveSecret(Stored previous, ProfileDTO request) {
        String secret = request.apiKey();
        if (secret == null || secret.isEmpty()) {
            if (previous != null && previous.url().equals(request.url())) {
                return vault.decrypt(previous);
            }
            throw new BusinessException(WorkbenchErrorCode.KEY);
        }
        if (!secret.matches("[!-~]+") || vault.reusesStartupKey(request.url(), secret)) {
            throw new BusinessException(WorkbenchErrorCode.KEY);
        }
        credentials.checkContent(secret, json, List.of(admin, encryptionKey));
        for (Stored other : models.profiles()) {
            if (!request.url().equals(other.url()) && vault.decrypt(other).equals(secret)) {
                throw new BusinessException(WorkbenchErrorCode.KEY);
            }
        }
        return secret;
    }

    /** 模型地址不允许携带用户信息、查询参数或片段。明文 HTTP 仅用于本机服务。 */
    private boolean isSafeAddress(String address) {
        URI uri = URI.create(address);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || uri.getPort() > 65535 || uri.getPort() == 0) {
            return false;
        }
        return "https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost()));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void activate(String caller, String id) {
        lockIdle(caller);
        if (ModelVault.STARTUP.equals(id)) {
            Profile initial = vault.startup();
            if (!initial.configured() || initial.model().isBlank() || !isSafeAddress(initial.url())) {
                throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
            }
        } else {
            vault.decrypt(get(id));
        }
        models.activate(id);
    }

    private Stored get(String id) {
        Stored profile = models.find(id);
        if (profile == null || !id.equals(profile.id())) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        return profile;
    }

    private State lockIdle(String caller) {
        authorize(caller);
        State current = models.lock(true);
        if (current == null || models.busy()) {
            throw new BusinessException(WorkbenchErrorCode.BUSY);
        }
        return current;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockForSubmission() {
        if (models.lock(false) == null) {
            throw new IllegalStateException("未找到模型配置状态。");
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public Destination destination(String caller, String sessionId) {
        Detail detail = requireConversation(caller, sessionId);
        State state = models.current();
        String url = endpoint(state);
        return destination(caller, sessionId, state, url, detail);
    }

    /** {@inheritDoc} 锁顺序为模型状态、会话归属、队列。幂等重提不进入此方法。 */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void accept(String caller, String sessionId, String confirmation) {
        Detail detail = requireConversation(caller, sessionId);
        if (detail.archived()) {
            throw new BusinessException(WorkbenchErrorCode.ARCHIVED);
        }
        State state = models.current();
        String url = endpoint(state);
        Destination target = destination(caller, sessionId, state, url, detail);
        // 部署方在重启时改变了启动地址，也不能用下一条消息覆盖未结束任务的受理目标。
        if (target.required() && conversations.unfinished(sessionId)) {
            throw new BusinessException(WorkbenchErrorCode.ACTIVE);
        }
        if ((target.required() || confirmation != null)
                && (confirmation == null || !confirmation.equals(target.confirmation()))) {
            throw new BusinessException(WorkbenchErrorCode.CONFIRM);
        }
        conversations.remember(sessionId, hash(url));
    }

    private Detail requireConversation(String caller, String id) {
        Detail detail = conversations.detail(id, caller);
        if (detail == null || !id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        return detail;
    }

    private String endpoint(State state) {
        return ModelVault.STARTUP.equals(state.id()) ? vault.startup().url() : get(state.id()).url();
    }

    /** 升级前已有数据的会话按启动地址处理。只返回此次确认需要展示的目标，凭据另行校验。 */
    private Destination destination(String caller, String id, State state, String url, Detail detail) {
        String old = detail.endpointHash() == null ? hash(vault.startup().url()) : detail.endpointHash();
        if (!detail.existing() || hash(url).equals(old)) {
            return new Destination(false, null, null);
        }
        if (!isSafeAddress(url)) {
            throw new BusinessException(WorkbenchErrorCode.CONFIRM);
        }
        return new Destination(true, url, hash(caller + "\n" + id + "\n" + state.revision() + "\n" + url));
    }

}
