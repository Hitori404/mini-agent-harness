package com.xq.miniagent.tool;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Consumer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;
import java.io.UncheckedIOException;

/**
 * 管理一次请求的工作区。文件工具只能读写当前会话的文本，技能由各会话共享并只读加载。
 */
@Slf4j
final class Workspace {

    private static final int MAX_FILE_SIZE_BYTES = 64 * 1024;
    private static final int MAX_SKILL_SIZE_BYTES = 16 * 1024;

    private final Path workspaceRoot;
    private final Path sessionDirectory;

    /**
     * 确定本次请求的工作区和会话目录。
     *
     * @param workspaceRoot 配置的工作区根目录
     * @param sessionKey 任务资源提供者生成的会话目录名
     */
    Workspace(Path workspaceRoot, String sessionKey) {
        if (sessionKey == null || !sessionKey.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("会话目录名无效");
        }
        this.workspaceRoot = workspaceRoot.toAbsolutePath().normalize();
        this.sessionDirectory = this.workspaceRoot.resolve("sessions").resolve(sessionKey);
    }

    /** 检查实际读写目录。无法确定目录不存在时，禁止将该会话交给新调用者。 */
    /** 列表行号为零，搜索时行号从一开始，仅返回相对路径。 */
    record Match(String path, int line, String excerpt) {
    }

    List<Match> find(String query) {
        if (!hasSessionDirectory()) {
            return List.of();
        }
        List<Match> matches = new ArrayList<>();
        try {
            // 先检查根目录的每个祖先；遍历时不跟随链接，实际读文件仍复核所有路径分量。
            checkPath(sessionFile(".directory-check"), false);
            try (Stream<Path> entries = Files.walk(sessionDirectory)) {
                Iterator<Path> files = entries.iterator();
                while (files.hasNext() && matches.size() < 200) {
                    Path file = files.next();
                    if (!Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)
                            && !file.getFileName().toString().startsWith(".write-")) {
                        match(file, query, matches);
                    }
                }
            }
        } catch (IOException | UncheckedIOException failure) {
            throw new ToolFailure("无法列举会话目录");
        }
        return List.copyOf(matches);
    }

    private void match(Path file, String query, List<Match> matches) {
        String path = sessionDirectory.relativize(file).toString().replace('\\', '/');
        String body = readFile(path);
        if (query.isEmpty()) {
            matches.add(new Match(path, 0, ""));
            return;
        }
        String[] lines = body.split("\\R", -1);
        for (int i = 0; i < lines.length && matches.size() < 200; i++) {
            int at = lines[i].indexOf(query);
            if (at >= 0) {
                int from = Math.max(0, at - 30);
                matches.add(new Match(path, i + 1, lines[i].substring(from, Math.min(from + 160, lines[i].length()))));
            }
        }
    }

    String edited(String path, String target, String replacement) {
        String original = readFile(path);
        int at = original.indexOf(target);
        if (target.isEmpty() || at < 0 || original.lastIndexOf(target) != at) {
            throw new ToolFailure("局部编辑需要唯一匹配的非空原文");
        }
        String updated = original.substring(0, at) + replacement + original.substring(at + target.length());
        validateWrite(path, updated);
        return updated;
    }

    boolean hasSessionDirectory() {
        return !Files.notExists(sessionDirectory, LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * 按名称读取技能说明。
     *
     * @param skill 技能目录名，留空表示不使用技能
     * @return SKILL.md 原文，未指定技能时返回空字符串
     */
    String readSkill(String skill) {
        if (skill == null || skill.isBlank()) {
            return "";
        }
        if (!skill.matches("[\\p{L}\\p{N}_-]{1,64}")) {
            throw new IllegalArgumentException("技能名限 1 至 64 个字母、数字、下划线或连字符");
        }
        Path skillFile = workspaceRoot.resolve("skills").resolve(skill).resolve("SKILL.md");
        try {
            return readText(skillFile, MAX_SKILL_SIZE_BYTES);
        } catch (ToolFailure exception) {
            throw new IllegalArgumentException(exception.getMessage(), exception);
        } catch (IOException exception) {
            throw new IllegalArgumentException("请检查技能目录中的 SKILL.md 是否存在且使用 UTF-8 编码");
        }
    }

    /**
     * 读取当前会话的文本文件。
     *
     * @param path 会话目录下的相对路径
     * @return 文件的 UTF-8 文本
     */
    String readFile(String path) {
        try {
            return readText(sessionFile(path), MAX_FILE_SIZE_BYTES);
        } catch (NoSuchFileException exception) {
            throw new ToolFailure("会话文件不存在");
        } catch (IOException exception) {
            throw new ToolFailure("读取失败，请检查文件权限和 UTF-8 编码");
        }
    }

    /**
     * 先写同目录临时文件，再一次性替换目标，避免读到只写了一部分的内容。
     *
     * @param path 会话目录下的相对路径
     * @param content 要保存的文本，可为空字符串
     * @return 写入成功的提示
     */
    String writeFile(String path, String content) {
        return publish(path, content, Runnable::run);
    }

    /** 审批与最终替换共用同一套路径和 UTF-8 校验。只有确认不存在时才能按新建展示。 */
    String readOriginal(String path) {
        try {
            return readText(sessionFile(path), MAX_FILE_SIZE_BYTES);
        } catch (NoSuchFileException missing) {
            return null;
        } catch (IOException failure) {
            throw new ToolFailure("无法安全读取写入前的内容");
        }
    }

    /** 派发前检查路径、链接、编码与上限，不创建目录或文件。 */
    void validateWrite(String path, String content) {
        Path file = sessionFile(path);
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(content)) {
            throw new ToolFailure("写入内容不是有效的 UTF-8 文本");
        }
        if (content.getBytes(StandardCharsets.UTF_8).length > MAX_FILE_SIZE_BYTES) {
            throw new ToolFailure("写入内容超过 64 KiB");
        }
        try {
            checkPath(file, false);
        } catch (NoSuchFileException missing) {
            // 缺失的下级目录在写入已复核的内容时才创建。
        } catch (IOException failure) {
            throw new ToolFailure("无法核实会话目录");
        }
    }

    /** 临时文件在事务外准备，提交回调只包住最终路径复核和原子替换。 */
    String publish(String path, String content, Consumer<Runnable> commit) {
        validateWrite(path, content);
        Path file = sessionFile(path);
        try {
            checkPath(file, true);
            writeAtomically(file, content, commit);
            return "已写入 " + path;
        } catch (IOException exception) {
            throw new ToolFailure("写入会话文件失败，请检查目录权限和文件名");
        }
    }

    /**
     * 写临时文件失败时目标未变，只有开始原子替换后才可能产生不能确认的外部写入。
     * 清理异常不得覆盖原始结果，且日志不得包含路径或文件正文。
     */
    private void writeAtomically(Path file, String content, Consumer<Runnable> commit) throws IOException {
        Path temporary = Files.createTempFile(file.getParent(), ".write-", ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8, LinkOption.NOFOLLOW_LINKS);
            commit.accept(() -> replace(file, temporary, content));
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                log.warn("临时文件清理失败。");
            }
        }
    }

    /** 移动响应丢失时只核对已保存的版本，不能重做移动或把未确认的内容当成功。 */
    private void replace(Path file, Path temporary, String content) {
        try {
            checkPath(file, false);
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException uncertain) {
            try {
                if (Files.notExists(temporary, LinkOption.NOFOLLOW_LINKS)
                        && content.equals(readText(file, MAX_FILE_SIZE_BYTES))) {
                    return;
                }
            } catch (IOException | ToolFailure unreadable) {
                uncertain.addSuppressed(unreadable);
            }
            throw new UnknownToolOutcome();
        }
    }

    /**
     * 将工具传入的路径限制在会话目录内，同时支持两种路径分隔符。
     *
     * @param path 模型指定的相对路径
     * @return 当前会话下的文件路径
     */
    private Path sessionFile(String path) {
        String relativePath = path.replace('\\', '/');
        if (relativePath.isBlank() || relativePath.startsWith("/") || relativePath.contains(":")) {
            throw new ToolFailure("文件名必须是会话目录下的相对路径");
        }
        // 逐段排除上级目录、空名称和 Windows 保留名称。
        for (String part : relativePath.split("/", -1)) {
            if (part.isBlank() || part.endsWith(".") || part.endsWith(" ")) {
                throw new ToolFailure("文件路径中不能包含空名称、上级目录或末尾的点和空格");
            }
            if (part.matches("(?i)(con|aux|prn|nul|com[1-9]|lpt[1-9])(\\..*)?")) {
                throw new ToolFailure("文件名不能使用系统保留名称");
            }
        }
        try {
            return sessionDirectory.resolve(relativePath);
        } catch (InvalidPathException exception) {
            throw new ToolFailure("文件路径含有非法字符");
        }
    }

    /**
     * 检查每级目录及目标文件，拒绝通过链接跳转到工作区外。
     *
     * @param file 已确定所属目录的文件路径
     * @param createDirectories 是否为写操作创建缺失目录
     */
    private void checkPath(Path file, boolean createDirectories) throws IOException {
        Path current = workspaceRoot;
        // 从工作区根目录开始检查，每次只在已经检查过的目录里进入下一级。
        for (int index = workspaceRoot.getNameCount(); index < file.getNameCount(); index++) {
            if (createDirectories && Files.notExists(current, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(current);
            }
            if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS)) {
                throw new NoSuchFileException("目录不存在");
            }
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS) || !current.toRealPath().equals(current)) {
                throw new ToolFailure("工作区路径必须经过普通目录，禁止使用链接");
            }
            current = current.resolve(file.getName(index));
        }
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new ToolFailure("工作区只允许访问普通文件");
        }
    }

    /**
     * 限量读取文件并校验 UTF-8 编码。
     *
     * @param file 会话文件或技能文件的路径
     * @param byteLimit 允许读取的最大字节数
     * @return 完整文本
     */
    private String readText(Path file, int byteLimit) throws IOException {
        checkPath(file, false);
        try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(byteLimit + 1);
            if (bytes.length > byteLimit) {
                throw new ToolFailure("文件超过 " + (byteLimit / 1024) + " KiB");
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        }
    }
}
