package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.workbench.mapper.VersionMapper.Version;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A01、A04、A07 验证实际字节和版本完整性，使用测试专属目录。 */
class VersionStorageTest {
    @TempDir
    Path root;

    @ParameterizedTest
    @ValueSource(ints = {9_999_999, 10_000_000})
    @DisplayName("单文件上限内逐字节保留，同名文件独立")
    void boundary(int size) {
        VersionStorage storage = new VersionStorage(root);
        byte[] data = new byte[size];
        data[size - 1] = 42;
        Version first = storage.save("数据.csv", new ByteArrayInputStream(data), null);
        Version next = storage.save("数据.csv", new ByteArrayInputStream(new byte[]{1}), null);
        assertNotEquals(first.id(), next.id());
        assertArrayEquals(data, storage.read(first));
    }

    @Test
    @DisplayName("超一字节、越界名与同长度替换均拒绝")
    void denies() throws IOException {
        VersionStorage storage = new VersionStorage(root);
        assertThrows(BusinessException.class, () -> storage.save("大.txt",
                new ByteArrayInputStream(new byte[10_000_001]), null));
        assertThrows(BusinessException.class, () -> storage.type("../原件.txt"));
        Version file = storage.save("原件.txt", new ByteArrayInputStream(new byte[]{1}), null);
        Files.write(root.resolve(".versions").resolve(file.id()), new byte[]{2});
        assertThrows(BusinessException.class, () -> storage.read(file));
    }
}
