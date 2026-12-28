package com.xq.miniagent.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 使用测试值验证普通、管理和旧共享凭据相互隔离。 */
class CallerCredentialsTest {

    @ParameterizedTest
    @ValueSource(strings = {"bad id=secret", "alice=first,alice=second", "a=shared", "b=manager",
            "a=same,b=same", "a=wrong key", "bad=", "missing", "valid=first,"})
    @DisplayName("非法配置和重复密钥在启动时被拒绝，异常不回显配置内容")
    void rejectsOverlappingOrMalformedCredentials(String entries) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> new CallerCredentials(entries, "manager", "shared"));
        assertFalse(failure.getMessage().contains(entries));
    }

    @Test
    @DisplayName("个人编号区分大小写且密钥可含等号，旧共享密钥不能验证任一身份")
    void keepsPersonalAndAdministrativeAuthoritiesSeparate() {
        CallerCredentials credentials = new CallerCredentials("User=one=two,user=three", "manager", "old");
        assertEquals("User", credentials.authenticate("one=two"));
        assertEquals(Set.of("User", "user"), credentials.activeOwners());
        credentials.requireAdmin("manager");
        assertThrows(SecurityException.class, () -> credentials.authenticate("manager"));
        assertThrows(SecurityException.class, () -> credentials.authenticate("old"));
        assertThrows(SecurityException.class, () -> credentials.requireAdmin("old"));
        assertThrows(SecurityException.class, () -> credentials.requireAdmin("three"));
        assertThrows(IllegalArgumentException.class, () -> new CallerCredentials("", "old", "old"));
    }

    @Test
    @DisplayName("检查点拒绝双层 JSON 转义的个人及连接凭据，异常不携带密钥")
    void rejectsEscapedSecrets() {
        CallerCredentials credentials = new CallerCredentials("user=test\"key", "", "");
        ObjectMapper mapper = new ObjectMapper();
        for (String secret : List.of("test\"key", "connection\\key")) {
            String encoded = mapper.writeValueAsString(mapper.writeValueAsString(secret));
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> credentials.checkContent(encoded, mapper, List.of("connection\\key")));
            assertFalse(failure.getMessage().contains(secret));
        }
    }
}
