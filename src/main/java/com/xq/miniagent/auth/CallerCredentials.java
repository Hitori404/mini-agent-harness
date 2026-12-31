package com.xq.miniagent.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 只接受服务端配置的个人凭据。调用者编号可在轮换密钥后保持不变。 */
@Component
public final class CallerCredentials {
    private static final int MAX_JSON_ESCAPES = 2;
    private final Map<String, String> callers;
    private final String admin;

    /** 解析个人凭据。配置重复、格式错误或复用管理和旧共享密钥时抛出 IllegalArgumentException。 */
    public CallerCredentials(@Value("${agent.callers:}") String callers, @Value("${agent.admin-key}") String admin,
                             @Value("${agent.api-key}") String shared) {
        this.admin = admin;
        if (!admin.isBlank() && admin.equals(shared)) {
            throw new IllegalArgumentException("管理凭据不能使用旧共享密钥。");
        }
        this.callers = parseCallers(callers, admin, shared);
    }

    /** 按第一个等号拆分，保留密钥其余部分。重复和格式错误都不回显配置。 */
    private static Map<String, String> parseCallers(String entries, String admin, String shared) {
        if (entries.isBlank()) {
            return Map.of();
        }
        Map<String, String> configured = new HashMap<>();
        Set<String> reserved = new HashSet<>();
        reserved.add(admin);
        reserved.add(shared);
        for (String entry : entries.split(",", -1)) {
            String[] pair = entry.split("=", 2);
            if (pair.length != 2 || !pair[0].matches("[a-zA-Z0-9_-]{1,64}") || !pair[1].matches("[!-~]+")) {
                throw new IllegalArgumentException("普通调用者配置无效或凭据重复。");
            }
            if (!reserved.add(pair[1]) || configured.putIfAbsent(pair[0], pair[1]) != null) {
                throw new IllegalArgumentException("普通调用者配置无效或凭据重复。");
            }
        }
        return Map.copyOf(configured);
    }

    /** 返回个人凭据对应的稳定编号，凭据未配置或无效时抛出 SecurityException。 */
    public String authenticate(String credential) {
        byte[] supplied = credential.getBytes(StandardCharsets.UTF_8);
        // 完整比较已配置的个人密钥，调用者不能从请求字段指定身份。
        for (Map.Entry<String, String> entry : callers.entrySet()) {
            if (MessageDigest.isEqual(entry.getValue().getBytes(StandardCharsets.UTF_8), supplied)) {
                return entry.getKey();
            }
        }
        throw new SecurityException();
    }

    /** 返回本次启动获准使用的调用者编号，供任务调度过滤停用的身份。 */
    public Set<String> activeOwners() {
        return Set.copyOf(callers.keySet());
    }

    /** 只向已认证的工作台说明能否提交核实决定，不返回凭据内容。 */
    public boolean resolutionEnabled() {
        return !admin.isBlank();
    }

    /** 检查部署加密密钥是否复用了个人或管理凭据。 */
    public boolean isReserved(String key) {
        return callers.containsValue(key) || admin.equals(key);
    }

    /** 单独验证人工核实的管理凭据。未启用或凭据无效时抛出 SecurityException。 */
    public void requireAdmin(String credential) {
        if (admin.isBlank() || !MessageDigest.isEqual(admin.getBytes(StandardCharsets.UTF_8),
                credential.getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException();
        }
    }

    /** 检查待保存的内容，包含个人或连接凭据时抛出不带密钥原文的 IllegalArgumentException。 */
    public void checkContent(String text, ObjectMapper mapper, Iterable<String> secrets) {
        // 上游可能回显任意一名调用者的密钥。
        for (String key : callers.values()) {
            checkSecret(text, key, mapper);
        }
        // 管理、模型、数据库和已停用的共享密钥使用同一套检查。
        for (String secret : secrets) {
            if (!secret.isBlank()) {
                checkSecret(text, secret, mapper);
            }
        }
    }

    /** 用 mapper 编码 secret，检查 text 中的原文、普通 JSON 字段和嵌套的工具参数。 */
    /** 构造不向调用者暴露凭据的增量检查器。 */
    public VisibleText visibleText(ObjectMapper mapper, Iterable<String> secrets) {
        return new VisibleText(callers.values(), secrets, mapper);
    }

    private void checkSecret(String text, String secret, ObjectMapper mapper) {
        String value = secret;
        // 工具参数先序列化成字符串，再随整个检查点序列化一次。
        for (int depth = 0; depth <= MAX_JSON_ESCAPES; depth++) {
            if (text.contains(value)) {
                throw new IllegalArgumentException("执行现场含有连接凭据。");
            }
            if (depth == MAX_JSON_ESCAPES) {
                return;
            }
            String quoted = mapper.writeValueAsString(value);
            if (quoted.length() == value.length() + 2) {
                return;
            }
            value = quoted.substring(1, quoted.length() - 1);
        }
    }
}
