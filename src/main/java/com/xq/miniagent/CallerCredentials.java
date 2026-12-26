package com.xq.miniagent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/** 只接受服务端配置的个人凭据。调用者编号可在轮换密钥后保持不变。 */
@Component
public final class CallerCredentials {
    private final Map<String, String> callers = new HashMap<>();
    private final String admin;

    /** 解析 callers 中的编号与密钥，禁止重复配置或复用管理员 admin 和旧共享密钥 shared。 */
    public CallerCredentials(@Value("${agent.callers:}") String callers, @Value("${agent.admin-key}") String admin,
                             @Value("${agent.api-key}") String shared) {
        this.admin = admin;
        if (!admin.isBlank() && admin.equals(shared)) {
            throw new IllegalArgumentException("管理凭据不能使用旧共享密钥。");
        }
        if (callers.isBlank()) {
            return;
        }
        // 每个编号和密钥都只能出现一次，错误信息中不包含配置原文。
        for (String entry : callers.split(",", -1)) {
            String[] pair = entry.split("=", 2);
            if (pair.length != 2 || !pair[0].matches("[a-zA-Z0-9_-]{1,64}") || !pair[1].matches("[!-~]+")
                    || pair[1].equals(admin) || pair[1].equals(shared) || this.callers.containsValue(pair[1])
                    || this.callers.putIfAbsent(pair[0], pair[1]) != null) {
                throw new IllegalArgumentException("普通调用者配置无效或凭据重复。");
            }
        }
    }

    /** 仅从 credential 取得普通调用者的稳定编号，未配置或无效时拒绝。 */
    public String Authenticate(String credential) {
        byte[] supplied = credential.getBytes(StandardCharsets.UTF_8);
        // 完整比较已配置的个人密钥，调用者不能从请求字段指定身份。
        for (var entry : callers.entrySet()) {
            if (MessageDigest.isEqual(entry.getValue().getBytes(StandardCharsets.UTF_8), supplied)) {
                return entry.getKey();
            }
        }
        throw new SecurityException();
    }

    /** 返回本次启动获准使用的调用者编号，供任务调度过滤停用的身份。 */
    public java.util.Set<String> ActiveOwners() {
        return java.util.Set.copyOf(callers.keySet());
    }

    /** 单独验证人工核实使用的 credential。 */
    public void RequireAdmin(String credential) {
        if (admin.isBlank() || !MessageDigest.isEqual(admin.getBytes(StandardCharsets.UTF_8),
                credential.getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException();
        }
    }

    /** 用 mapper 检查 text 中的个人密钥和其他连接凭据 secrets，不向其他组件提供个人密钥。 */
    public void CheckContent(String text, ObjectMapper mapper, Iterable<String> secrets) {
        // 上游可能回显任意一名调用者的密钥。
        for (String key : callers.values()) {
            CheckSecret(text, key, mapper);
        }
        // 管理、模型、数据库和已停用的共享密钥使用同一套检查。
        for (String secret : secrets) {
            if (!secret.isBlank()) {
                CheckSecret(text, secret, mapper);
            }
        }
    }

    /** 用 mapper 编码 secret，检查 text 中的原文、普通 JSON 字段和嵌套的工具参数。 */
    private void CheckSecret(String text, String secret, ObjectMapper mapper) {
        String value = secret;
        // 工具参数先序列化成字符串，再随整个检查点序列化一次。
        for (int depth = 0; depth <= 2; depth++) {
            if (text.contains(value)) {
                throw new IllegalArgumentException("执行现场含有连接凭据。");
            }
            String quoted = mapper.writeValueAsString(value);
            if (quoted.length() == value.length() + 2) {
                return;
            }
            value = quoted.substring(1, quoted.length() - 1);
        }
    }
}
