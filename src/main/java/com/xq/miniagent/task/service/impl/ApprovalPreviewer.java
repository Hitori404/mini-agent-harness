package com.xq.miniagent.task.service.impl;

import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.task.CheckpointCodec;
import com.xq.miniagent.task.vo.ApprovalPreviewVO;
import com.xq.miniagent.tool.ExampleRunResourceProvider;
import com.xq.miniagent.tool.ExampleRunResourceProvider.WritePreview;
import com.xq.miniagent.tool.ToolArguments;
import com.xq.miniagent.tool.ToolIdentity;
import com.xq.miniagent.workbench.service.AnalysisService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** 在事务外构造可展示的内容。涉及判断的正文不能删减，无法安全展示就不生成申请。 */
@Component
@RequiredArgsConstructor
final class ApprovalPreviewer {
    private static final Pattern PRIVATE_FIELD = Pattern.compile(
            "(?i)password|passwd|secret|token|authorization|cookie|credential|api[-_]?key|private[-_]?key");
    private static final Pattern UNSAFE = Pattern.compile(
            "(?i)(?<![a-z])[a-z]:[/\\\\]|\\\\\\\\|(?:^|[\\s\"'=:(])/(?!/)[^\\s]|/(?:home|users|root|var|etc|tmp)/|"
                    + "bearer\\s+\\S+|"
                    + "(?:password|passwd|secret|token|cookie|api[-_]?key|authorization)[\"'\\s]*[:=]|"
                    + "-----BEGIN [^\\r\\n]*PRIVATE KEY|\\bsk-[a-zA-Z0-9_-]{12,}");

    private final ExampleRunResourceProvider resources;
    private final ObjectMapper mapper;
    private final CheckpointCodec codec;
    private final AnalysisService analysis;

    /** 只保存摘要及校验值，完整预览仅用于当前请求。 */
    record Preview(String summary, String fingerprint, ApprovalPreviewVO view) {
    }

    Preview build(RunState state, int attempt) {
        ToolIdentity identity = state.CurrentIdentity();
        if (identity == null || !state.Call().name().equals(identity.definition().name())) {
            throw new IllegalArgumentException("缺少工具身份。");
        }
        requireSafe(state.Call().name());
        if ("execute_python".equals(identity.originalName()) && identity.serviceId() == null
                && state.request().options() != null && state.request().options().python()) {
            analysis.validate(state.Call().argumentsJson(), state.request().options().files());
            ObjectNode args = new ToolArguments(mapper).parse(state.Call().argumentsJson());
            ApprovalPreviewVO view = new ApprovalPreviewVO(null, null, null, null, "离线 Python",
                    "在一次性禁网实例中读取所列版本，产物均新建版本。请审阅全部代码。", args);
            return new Preview("运行离线分析", fingerprint(state, attempt, view), view);
        }
        if (identity.serviceId() != null) {
            requireSafe(identity.originalName());
            requireSafe(identity.definition().description());
            ObjectNode arguments = new ToolArguments(mapper).parse(state.Call().argumentsJson());
            redact(arguments, 0);
            ApprovalPreviewVO view = new ApprovalPreviewVO(null, null, null, null, identity.originalName(),
                    identity.definition().description(), arguments);
            return new Preview("调用远端工具", fingerprint(state, attempt, view), view);
        }
        if (!"write_file".equals(identity.originalName()) && !"edit_file".equals(identity.originalName())) {
            throw new IllegalArgumentException("不支持的工具。");
        }
        WritePreview file = resources.previewWrite(state.request().sessionId(), state.Call().name(),
                state.Call().argumentsJson());
        requireSafe(file.path());
        requireSafe(file.content());
        String original = file.original();
        if (original != null) {
            requireSafe(original);
        }
        String diff = original == null ? null : difference(original, file.content());
        ApprovalPreviewVO view = new ApprovalPreviewVO(file.path(), original, file.content(), diff, null, null, null);
        return new Preview(original == null ? "新建会话文件" : "覆盖会话文件", fingerprint(state, attempt, view), view);
    }

    /** 指纹还包括脱敏前的调用与原工具身份，避免相同显示文本放行不同参数。 */
    private String fingerprint(RunState state, int attempt, ApprovalPreviewVO view) {
        try {
            byte[] data = mapper.writeValueAsBytes(List.of(state.taskId(), state.request().sessionId(), state.round(),
                    state.step(), attempt, state.Call(), state.CurrentIdentity(), view));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("无法核对审批内容。", failure);
        }
    }

    /** 保留共同前后行，中间变化按整块显示，时间和空间均随文本线性增长。 */
    private String difference(String original, String content) {
        String[] before = original.split("\n", -1);
        String[] after = content.split("\n", -1);
        int first = 0;
        while (first < before.length && first < after.length && before[first].equals(after[first])) {
            first++;
        }
        int endBefore = before.length;
        int endAfter = after.length;
        while (endBefore > first && endAfter > first && before[endBefore - 1].equals(after[endAfter - 1])) {
            endBefore--;
            endAfter--;
        }
        StringBuilder diff = new StringBuilder();
        for (int i = first; i < endBefore; i++) {
            diff.append("- ").append(before[i]).append('\n');
        }
        for (int i = first; i < endAfter; i++) {
            diff.append("+ ").append(after[i]).append('\n');
        }
        return diff.toString();
    }

    /** 认证字段只展示占位符，其他内容若含敏感信息则不能安全预览。 */
    private void redact(JsonNode value, int depth) {
        if (depth > 32) {
            throw new IllegalArgumentException("参数层次过深。");
        }
        if (value instanceof ObjectNode object) {
            for (String key : object.propertyNames()) {
                requireSafe(key);
                if (PRIVATE_FIELD.matcher(key).find()) {
                    object.put(key, "[已隐藏]");
                } else {
                    redact(object.get(key), depth + 1);
                }
            }
        } else if (value.isArray()) {
            for (JsonNode child : value) {
                redact(child, depth + 1);
            }
        } else if (value.isString()) {
            requireSafe(value.stringValue());
        }
    }

    void requireSafe(String text) {
        codec.checkContent(text);
        if (UNSAFE.matcher(text).find()) {
            throw new IllegalArgumentException("无法安全展示内容。");
        }
    }
}
