package com.xq.miniagent.workbench;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import com.xq.miniagent.workbench.mapper.ModelMapper.Stored;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Profile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** 只在服务端处理模型密钥。每次保存使用独立随机数，并将密文绑定到配置编号和目标地址。 */
@Component
public final class ModelVault {
    /** 启动配置仅引用部署参数，不把启动密钥复制到数据库。 */
    public static final String STARTUP = "startup";
    private static final int NONCE_BYTES = 12;
    private final SecureRandom random = new SecureRandom();
    private final ModelMapper models;
    private final SecretKeySpec key;
    private final Profile startup;
    private final String initialSecret;

    /** 空密钥禁用新增与编辑。配置的密钥必须是独立的 32 字节 Base64 值，错误不回显原文。 */
    public ModelVault(ModelMapper models, CallerCredentials credentials, @Value("${agent.workbench.key:}") String encoded,
                      @Value("${agent.model.url}") String url, @Value("${agent.model.name}") String model,
                      @Value("${agent.context-tokens}") int tokens, @Value("${agent.model.api-key}") String secret) {
        this.models = models;
        this.initialSecret = secret;
        this.startup = new Profile(STARTUP, "启动配置", url, model, tokens, !secret.isBlank(), false, true, false, false);
        if (!encoded.isBlank() && credentials.isReserved(encoded)) {
            throw new IllegalArgumentException("工作台加密密钥不能复用个人或管理凭据。");
        }
        this.key = parseKey(encoded, secret);
    }

    private SecretKeySpec parseKey(String encoded, String secret) {
        if (encoded.isBlank()) {
            return null;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(encoded);
            if (bytes.length == 32 && !encoded.equals(secret)) {
                return new SecretKeySpec(bytes, "AES");
            }
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("工作台加密密钥格式无效。");
        }
        throw new IllegalArgumentException("工作台需要独立的 32 字节加密密钥。");
    }

    /** 判断是否提供了密钥。未配置时绝不回退为明文保存。 */
    public boolean enabled() {
        return key != null;
    }

    /** 返回不含密钥的启动配置，调用者负责核验地址是否可展示。 */
    public Profile startup() {
        return startup;
    }

    /** 将目标地址或当前确认内容编码为固定长度摘要，避免会话表复制模型地址。 */
    public static String hash(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法计算模型地址摘要。", failure);
        }
    }

    /** 为指定配置和地址封装新密钥，失败时拒绝保存。 */
    public String encrypt(String id, String url, String secret) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] bytes = transform(Cipher.ENCRYPT_MODE, id, url, nonce, secret.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + bytes.length)
                .put(nonce).put(bytes).array());
    }

    /** 认证失败禁止向模型发请求，不得尝试使用其他配置的密钥。 */
    public String decrypt(Stored profile) {
        return decrypt(profile.id(), profile.url(), profile.encryptedKey());
    }

    /** 仅允许用加密时的服务编号和完整端点恢复凭据。 */
    public String decrypt(String id, String url, String encrypted) {
        ByteBuffer buffer = ByteBuffer.wrap(Base64.getDecoder().decode(encrypted));
        byte[] nonce = new byte[NONCE_BYTES];
        buffer.get(nonce);
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return new String(transform(Cipher.DECRYPT_MODE, id, url, nonce, bytes),
                StandardCharsets.UTF_8);
    }

    /** 检查启动凭据是否被用于其他地址。 */
    public boolean reusesStartupKey(String url, String secret) {
        return !url.equals(startup.url()) && initialSecret.equals(secret);
    }

    /** 防止启动或动态模型的密钥出现在配置展示字段及检查点中，包含未启用的配置。 */
    public List<String> secrets() {
        List<String> secrets = new ArrayList<>();
        secrets.add(initialSecret);
        if (enabled()) {
            models.profiles().stream().map(this::decrypt).forEach(secrets::add);
        }
        return List.copyOf(secrets);
    }

    private byte[] transform(int mode, String id, String url, byte[] nonce, byte[] bytes) {
        if (!enabled()) {
            throw new IllegalStateException("工作台加密密钥未配置。");
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD((id + "\n" + url).getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("模型凭据不可用。", failure);
        }
    }
}
