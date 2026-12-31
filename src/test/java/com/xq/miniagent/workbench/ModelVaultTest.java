package com.xq.miniagent.workbench;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import com.xq.miniagent.workbench.mapper.ModelMapper.Stored;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** 验证模型密钥的保存、重启读取和跨服务隔离，所有凭据均为测试值。 */
class ModelVaultTest {
    private static final String URL = "https://example.org/chat";
    private static final String KEY = Base64.getEncoder().encodeToString(new byte[32]);

    private ModelVault vault(String key) {
        return new ModelVault(mock(ModelMapper.class), new CallerCredentials("", "", ""), key,
                URL, "initial", 8192, "initial-secret");
    }

    @Test
    @DisplayName("重启后可用原加密密钥读取，同一内容每次保存的密文不同")
    void bindsCiphertextToProfileAndEndpoint() {
        ModelVault vault = vault(KEY);
        String secret = UUID.randomUUID().toString();
        String encrypted = vault.encrypt("id", URL, secret);
        assertFalse(encrypted.contains(secret));
        assertNotEquals(encrypted, vault.encrypt("id", URL, secret));
        Stored profile = new Stored("id", "test", URL, "test", 4096, encrypted);
        assertEquals(secret, vault(KEY).decrypt(profile));
        assertThrows(IllegalStateException.class, () -> vault.decrypt(
                new Stored("id", "test", URL + "/other", "test", 4096, encrypted)));
        assertThrows(IllegalStateException.class, () -> vault.decrypt(
                new Stored("other", "test", URL, "test", 4096, encrypted)));
        assertTrue(vault.reusesStartupKey(URL + "/other", "initial-secret"));
    }

    @Test
    @DisplayName("加密密钥缺失、配置错误或被替换时不会按明文读取或回退")
    void rejectsUnavailableKeys() {
        ModelVault missing = vault("");
        assertFalse(missing.enabled());
        assertThrows(IllegalStateException.class, () -> missing.encrypt("id", URL, "secret"));
        assertThrows(IllegalArgumentException.class, () -> vault("not-base64"));
        assertThrows(IllegalArgumentException.class, () -> vault("YWJj"));
        CallerCredentials owner = new CallerCredentials("alice=" + KEY, "", "");
        assertThrows(IllegalArgumentException.class, () -> new ModelVault(mock(ModelMapper.class), owner, KEY,
                URL, "initial", 8192, "initial-secret"));
        byte[] different = new byte[32];
        different[0] = 1;
        Stored profile = new Stored("id", "test", URL, "test", 4096, vault(KEY).encrypt("id", URL, "secret"));
        ModelVault rotated = vault(Base64.getEncoder().encodeToString(different));
        assertThrows(IllegalStateException.class, () -> rotated.decrypt(profile));
    }
}
