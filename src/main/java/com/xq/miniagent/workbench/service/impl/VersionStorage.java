package com.xq.miniagent.workbench.service.impl;

import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.workbench.enums.WorkbenchErrorCode;
import com.xq.miniagent.workbench.mapper.VersionMapper.Version;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/** 原件与可编辑的会话目录分开存放，文件名始终由服务端生成。 */
@Component
final class VersionStorage {
    static final int LIMIT = 10_000_000;
    private final Path root;

    VersionStorage(@Value("${agent.workspace}") Path workspace) {
        root = workspace.toAbsolutePath().normalize().resolve(".versions");
    }

    String type(String name) {
        if (name == null || name.length() > 180 || name.startsWith(".")
                || !name.matches("[\\p{L}\\p{M}\\p{N} _().-]+\\.[a-zA-Z]+")) {
            throw new BusinessException(WorkbenchErrorCode.FORMAT);
        }
        return switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "txt" -> "text/plain";
            case "md" -> "text/markdown";
            case "csv" -> "text/csv";
            case "json" -> "application/json";
            case "pdf" -> "application/pdf";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> throw new BusinessException(WorkbenchErrorCode.FORMAT);
        };
    }

    private Path path(String id) throws IOException {
        if (!id.matches("[0-9a-f-]{36}")) {
            throw new IllegalArgumentException("版本标识无效。");
        }
        Files.createDirectories(root);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(root.getParent(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("存储位置无效。");
        }
        return root.resolve(id);
    }

    Version save(String name, InputStream stream, String session) {
        type(name);
        String id = UUID.randomUUID().toString();
        try {
            byte[] data = stream.readNBytes(LIMIT + 1);
            if (data.length > LIMIT) {
                throw new BusinessException(WorkbenchErrorCode.TOO_LARGE);
            }
            Path path = path(id);
            Files.write(path, data, StandardOpenOption.CREATE_NEW, LinkOption.NOFOLLOW_LINKS);
            return new Version(id, name, data.length, digest(data), session);
        } catch (IOException failure) {
            throw new IllegalStateException("文件保存失败。", failure);
        }
    }

    byte[] read(Version version) {
        try {
            Path file = path(version.id());
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                try (InputStream stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] data = stream.readNBytes(LIMIT + 1);
                    if (data.length == version.size() && data.length <= LIMIT && digest(data).equals(version.digest())) {
                        return data;
                    }
                }
            }
        } catch (IOException failure) {
            throw new BusinessException(WorkbenchErrorCode.MISSING);
        }
        throw new BusinessException(WorkbenchErrorCode.MISSING);
    }

    void discard(String id) {
        try {
            Files.deleteIfExists(path(id));
        } catch (IOException failure) {
            throw new IllegalStateException("暂存清理失败。", failure);
        }
    }

    private String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法核对原件。", failure);
        }
    }
}
