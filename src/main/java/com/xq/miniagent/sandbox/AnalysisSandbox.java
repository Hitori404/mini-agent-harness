package com.xq.miniagent.sandbox;

import com.alibaba.opensandbox.sandbox.Sandbox;
import com.alibaba.opensandbox.sandbox.domain.exceptions.SandboxException;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.Execution;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.RunCommandRequest;
import com.alibaba.opensandbox.sandbox.domain.models.execd.filesystem.WriteEntry;
import com.xq.miniagent.model.ModelFile;
import com.xq.miniagent.tool.ToolFailure;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/** 单次分析使用独立实例。复用受控网关的镜像、实例身份、拒绝策略、出网和无特权检查。 */
@Slf4j
@Component
public final class AnalysisSandbox {
    // OpenSandbox 接收八进制权限的数字文本，SDK 直接把整数转成字符串。Java 字面量 0444 会被传为 292。
    private static final int READ_ONLY_MODE = 444;
    private static final int LIMIT = 10_000_000;
    private final SandboxSettings settings;
    private final ObjectMapper json;
    private final Semaphore capacity = new Semaphore(1);
    private final ConcurrentHashMap<String, Runnable> active = new ConcurrentHashMap<>();

    private final String image;

    /** 注入与常规操作相同的可信控制端，分析镜像必须单独配置。 */
    public AnalysisSandbox(SandboxSettings settings, ObjectMapper json,
                           @Value("${agent.analysis.image:}") String image) {
        this.settings = settings;
        this.json = json;
        this.image = image;
    }

    /** 必须由部署方显式指定受信任的离线镜像。 */
    public boolean enabled() {
        return !image.isBlank() && !settings.url().isBlank() && !settings.key().isBlank() && !settings.probe().isBlank();
    }

    /** 在停止事务提交后销毁本次实例，不影响同会话的固定操作沙箱。 */
    public void stop(String task) {
        Runnable cancel = active.get(task);
        if (cancel != null) {
            Thread.startVirtualThread(cancel);
        }
    }

    /** 按批准的版本传入数据。仅在验证清单且确认实例已停用后返回完整产物。 */
    public List<Artifact> run(String task, String code, List<ModelFile> inputs, List<String> outputs,
                              BooleanSupplier stopped) {
        if (!enabled() || !capacity.tryAcquire()) {
            throw new ToolFailure("离线分析未启用或正在使用");
        }
        SandboxSettings isolated = new SandboxSettings(settings.url(), settings.key(), image, settings.probe(),
                Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofSeconds(30), Duration.ofSeconds(65),
                0, Duration.ofSeconds(1));
        OpenSandboxGateway gateway = new OpenSandboxGateway(isolated, json);
        String ticket = "analysis-" + UUID.randomUUID();
        String phase = "实例准备";
        try {
            requireActive(stopped);
            String id = gateway.create(ticket);
            active.put(task, () -> terminate(gateway, ticket, id));
            try (SandboxGateway.Channel channel = connectReady(gateway, ticket, id, stopped)) {
                Sandbox sandbox = ((OpenSandboxChannel) channel).analysisInstance();
                requireActive(stopped);
                phase = "传入获批原件";
                prepare(sandbox, code, inputs, outputs);
                phase = "执行";
                requireActive(stopped);
                execute(sandbox, List.of("/opt/analysis/runner.py"), "代码执行失败、超时或超出资源限制");
                requireActive(stopped);
                phase = "验证产物";
                execute(sandbox, List.of("/opt/analysis/validate.py", "output"), "产物类型、大小或清单不符");
                phase = "读取产物";
                List<Artifact> artifacts = read(sandbox, outputs);
                phase = "回收";
                return artifacts;
            } finally {
                active.remove(task);
                gateway.remove(ticket, id);
            }
        } catch (SandboxException | SandboxFault | IOException failure) {
            log.warn("离线分析未发布 phase={} type={}", phase, failure.getClass().getSimpleName());
            throw new ToolFailure("分析在" + phase + "时未能确认隔离或传输，未发布成果");
        } finally {
            capacity.release();
            gateway.close();
        }
    }

    /** 创建返回 202 后边车可能仍未就绪。只对同一实例轮询就绪，策略不符则立即失败。 */
    private SandboxGateway.Channel connectReady(OpenSandboxGateway gateway, String ticket, String id,
                                                 BooleanSupplier stopped) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (true) {
            requireActive(stopped);
            try {
                return gateway.connect(ticket, id);
            } catch (SandboxFault failure) {
                if (failure.kind() != SandboxFault.Kind.UNAVAILABLE || System.nanoTime() >= deadline
                        || Thread.currentThread().isInterrupted()) {
                    throw failure;
                }
                LockSupport.parkNanos(Duration.ofMillis(350).toNanos());
            }
        }
    }

    private void terminate(OpenSandboxGateway gateway, String ticket, String id) {
        try {
            gateway.remove(ticket, id);
        } catch (SandboxFault failure) {
            log.warn("分析实例终止未确认，执行端仍将执行回收");
        }
    }

    private void requireActive(BooleanSupplier stopped) {
        if (stopped.getAsBoolean()) {
            throw new ToolFailure("已停止分析");
        }
    }

    private void prepare(Sandbox sandbox, String code, List<ModelFile> files, List<String> outputs) {
        List<Input> inputs = files.stream().map(file -> new Input(file.id(), file.name())).toList();
        byte[] manifest = json.writeValueAsBytes(new Job(code, inputs, outputs));
        List<WriteEntry> entries = new ArrayList<>();
        entries.add(WriteEntry.builder().path("/tmp/job.json").data(manifest).mode(READ_ONLY_MODE).build());
        for (ModelFile file : files) {
            entries.add(WriteEntry.builder().path("/tmp/input/" + file.id()).data(file.data()).mode(READ_ONLY_MODE).build());
        }
        sandbox.files().write(entries);
        execute(sandbox, List.of("/opt/analysis/validate.py", "input"), "不支持扫描件、损坏文件、活动内容或过度展开的文档");
    }

    private void execute(Sandbox sandbox, List<String> args, String reason) {
        List<String> command = new ArrayList<>(List.of("/usr/local/bin/python", "-IB"));
        command.addAll(args);
        RunCommandRequest request = RunCommandRequest.builder().argv(command)
                .workingDirectory("/tmp/output").uid(65534).gid(65534)
                .envs(Map.of("EXPECTED_INSTANCE", sandbox.getId())).timeout(Duration.ofSeconds(60)).build();
        Execution result = sandbox.commands().run(request);
        if (result.getError() != null || !Integer.valueOf(0).equals(result.getExitCode())) {
            throw new ToolFailure(reason);
        }
    }

    private List<Artifact> read(Sandbox sandbox, List<String> outputs) throws IOException {
        List<Artifact> artifacts = new ArrayList<>();
        for (String name : outputs) {
            try (InputStream input = sandbox.filesWithIdentity(65534, 65534).readStream("/tmp/output/" + name)) {
                byte[] data = input.readNBytes(LIMIT + 1);
                if (data.length > LIMIT) {
                    throw new ToolFailure("单项产物超过 10 MB");
                }
                artifacts.add(new Artifact(name, data));
            }
        }
        return artifacts;
    }

    /** 经过独立校验的产物，仅供发布事务暂存。 */
    public record Artifact(String name, byte[] data) {
    }

    /** 清单中仅含允许读取的版本与展示名。 */
    private record Input(String id, String name) {
    }

    /** 固定入口读取的作业清单，代码从不拼入命令。 */
    private record Job(String code, List<Input> inputs, List<String> outputs) {
    }
}
