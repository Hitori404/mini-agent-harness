package com.xq.miniagent.task;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.auth.VisibleText;
import com.xq.miniagent.workbench.ModelVault;
import com.xq.miniagent.workbench.mapper.ConnectorMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 对模型、工具和人工补录产生的现场应用相同的容量和敏感内容限制。 */
@Component
public final class CheckpointCodec {
    private static final Pattern CREDENTIAL_HEADER = Pattern.compile(
            "(?is)(?:authorization|x-api-key|api-key|mcp-session-id)[\\\\\"'\\s]*[:=]");

    private final ObjectMapper mapper;
    private final CallerCredentials credentials;
    private final int maxBytes;
    private final List<String> secrets;
    private final ModelVault vault;
    private final ConnectorMapper connectors;

    private List<String> protectedValues() {
        List<String> values = new ArrayList<>(secrets);
        values.addAll(vault.secrets());
        for (ConnectorMapper.Entry entry : connectors.list()) {
            if (entry.encryptedKey() != null) {
                values.add(vault.decrypt(entry.id(), entry.endpoint(), entry.encryptedKey()));
            }
        }
        return values;
    }

    /** 在请求前取一次凭据快照，不为每个增量访问数据库。 */
    public VisibleText newFilter() {
        List<String> protectedValues = protectedValues();
        return credentials.visibleText(mapper, protectedValues);
    }

    /** 设置 UTF-8 字节上限和待拦截的连接凭据，原值只在检查过程中使用。 */
    public CheckpointCodec(ObjectMapper mapper, CallerCredentials credentials,
                           @Value("${agent.checkpoint-bytes:4194304}") int maxBytes,
                           @Value("${agent.api-key}") String shared,
                           @Value("${agent.admin-key}") String admin,
                           @Value("${spring.datasource.password}") String database,
                           @Value("${agent.sandbox.key:}") String sandbox, ModelVault vault,
                           @Value("${agent.workbench.key:}") String encryptionKey,
                           ConnectorMapper connectors) {
        this.connectors = connectors;
        this.mapper = mapper;
        this.credentials = credentials;
        this.maxBytes = maxBytes;
        this.secrets = List.of(shared, admin, database, sandbox, encryptionKey);
        this.vault = vault;
    }

    /** 读取存量现场，不因重启后调低限制而阻断人工终止。空串表示从未登记。 */
    public RunState decode(String json) {
        return json.isEmpty() ? null : mapper.readValue(json, RunState.class);
    }

    /** 编码完整执行现场，超出 UTF-8 上限或命中敏感内容时拒绝继续调用外部服务。 */
    public String encode(RunState state) {
        String json = mapper.writeValueAsString(state);
        if (json.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            throw new IllegalArgumentException("执行现场超出大小限制。");
        }
        checkContent(json);
        return json;
    }

    /** 拦截服务凭据及认证头，异常不带入原始内容。 */
    public void checkContent(String text) {
        List<String> protectedValues = protectedValues();
        credentials.checkContent(text, mapper, protectedValues);
        if (CREDENTIAL_HEADER.matcher(text).find()) {
            throw new IllegalArgumentException("执行现场含有认证头。");
        }
    }
}
