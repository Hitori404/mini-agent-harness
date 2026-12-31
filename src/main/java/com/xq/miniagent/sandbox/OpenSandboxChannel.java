package com.xq.miniagent.sandbox;

import com.alibaba.opensandbox.sandbox.Sandbox;
import com.alibaba.opensandbox.sandbox.domain.exceptions.SandboxException;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.Execution;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.RunCommandRequest;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** 每次操作都用固定 argv 启动无特权进程。仅通过进程环境传输限长数据，不拼接脚本。 */
final class OpenSandboxChannel implements SandboxGateway.Channel {
    private static final int TOOL_UID = 65534;
    private static final String SCRIPT = loadScript();
    private final Sandbox sandbox;
    private final SandboxSettings settings;
    private final String host;
    private boolean failed;

    OpenSandboxChannel(Sandbox sandbox, SandboxSettings settings) {
        this.sandbox = sandbox;
        this.settings = settings;
        String[] target = settings.probe().split(":");
        host = execute("check", Map.of("ADDRESS", target[0], "PORT", target[1]));
        checkClean();
    }

    private static String loadScript() {
        try {
            return new ClassPathResource("sandbox/operation.py").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("缺少沙箱固定操作程序", failure);
        }
    }

    /** {@inheritDoc} 只接受与本次随机标识对应的结果，异常连接不得继续复用。 */
    @Override
    public String run(SandboxGateway.Operation operation, String text) {
        if (failed) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        if (operation == SandboxGateway.Operation.CLOCK) {
            ZoneId zone = ZoneId.systemDefault();
            String name = zone.normalized() instanceof ZoneOffset offset
                    ? Integer.toString(offset.getTotalSeconds()) : zone.getId();
            String time = execute("clock", Map.of("ZONE", name));
            OffsetDateTime result = OffsetDateTime.parse(time);
            if (!zone.getRules().getOffset(result.toInstant()).equals(result.getOffset())) {
                throw new SandboxFault(SandboxFault.Kind.REJECTED);
            }
            return time;
        }
        String encoded = Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        return execute(operation.name().toLowerCase(Locale.ROOT), Map.of("DATA", encoded));
    }

    private String execute(String operation, Map<String, String> values) {
        String nonce = UUID.randomUUID().toString();
        Map<String, String> env = new HashMap<>(values);
        env.put("OP", operation);
        env.put("NONCE", nonce);
        env.put("EXPECTED_INSTANCE", sandbox.getId());
        RunCommandRequest request = RunCommandRequest.builder()
                .argv(List.of("/usr/local/bin/python", "-IB", "-c", SCRIPT))
                .workingDirectory("/tmp").uid(TOOL_UID).gid(TOOL_UID)
                .envs(env).timeout(settings.timeout()).build();
        failed = true;
        try {
            Execution result = sandbox.commands().run(request);
            StringBuilder output = new StringBuilder();
            result.getLogs().getStdout().forEach(line -> output.append(line.getText()));
            String reply = output.toString().stripTrailing();
            if (result.getError() != null || !Integer.valueOf(0).equals(result.getExitCode())
                    || !reply.startsWith(nonce + ":") || reply.length() > 88000) {
                throw new SandboxFault(SandboxFault.Kind.REJECTED);
            }
            byte[] bytes = Base64.getDecoder().decode(reply.substring(nonce.length() + 1));
            if (bytes.length > 64 * 1024) {
                throw new SandboxFault(SandboxFault.Kind.REJECTED);
            }
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            failed = false;
            return text;
        } catch (SandboxException | IllegalArgumentException | CharacterCodingException failure) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED, failure);
        }
    }

    Sandbox analysisInstance() {
        if (failed) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
        return sandbox;
    }

    private void checkClean() {
        if (failed || host.isBlank() || !host.equals(execute("clean", Map.of()))) {
            throw new SandboxFault(SandboxFault.Kind.REJECTED);
        }
    }

    /** {@inheritDoc} 关闭 SDK 客户端不会删除远端实例。清理检查失败由绑定服务负责停用。 */
    @Override
    public void close() {
        try (sandbox) {
            checkClean();
        }
    }
}
