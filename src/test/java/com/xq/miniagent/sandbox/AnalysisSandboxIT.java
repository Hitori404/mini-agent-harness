package com.xq.miniagent.sandbox;

import com.xq.miniagent.model.ModelFile;
import com.xq.miniagent.sandbox.AnalysisSandbox.Artifact;
import com.xq.miniagent.tool.ToolFailure;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 只在隔离验收环境使用真实镜像。每次分析的实例编号均由管理服务临时分配。 */
@EnabledIfEnvironmentVariable(named = "AGENT_TEST_SANDBOX", matches = "true")
@EnabledIfEnvironmentVariable(named = "AGENT_ANALYSIS_IMAGE", matches = ".+")
class AnalysisSandboxIT {
    private AnalysisSandbox newAnalysis() {
        SandboxSettings settings = new SandboxSettings(System.getenv("AGENT_SANDBOX_URL"),
                System.getenv("AGENT_SANDBOX_KEY"), System.getenv("AGENT_SANDBOX_IMAGE"),
                System.getenv("AGENT_SANDBOX_PROBE"), Duration.ofSeconds(30), Duration.ofMinutes(3),
                Duration.ofSeconds(5), Duration.ofSeconds(20), 2, Duration.ofSeconds(1));
        return new AnalysisSandbox(settings, new ObjectMapper(), System.getenv("AGENT_ANALYSIS_IMAGE"));
    }

    @Test
    @DisplayName("P04 写出后异常退出、内存耗尽和执行超时均不发布，停止后不能继续派发")
    void failedAnalysis() {
        AnalysisSandbox analysis = newAnalysis();
        String task = UUID.randomUUID().toString();
        List<String> files = List.of("结果.txt");
        String program = "from pathlib import Path\nPath('结果.txt').write_text('未结束')\n";
        for (String fault : List.of("raise RuntimeError()",
                "import resource\nresource.setrlimit(resource.RLIMIT_AS, (67000000, 67000000))\nbytearray(70000000)",
                "import time\ntime.sleep(75)")) {
            long start = System.nanoTime();
            ToolFailure failure = assertThrows(ToolFailure.class,
                    () -> analysis.run(task, program + fault, List.of(), files, () -> false));
            assertTrue(failure.getMessage().contains("执行"), failure::getMessage);
            if (fault.contains("sleep")) {
                assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() >= 55);
            }
        }
        ToolFailure stop = assertThrows(ToolFailure.class,
                () -> analysis.run(task, program, List.of(), files, () -> true));
        assertEquals("已停止分析", stop.getMessage());
    }

    @Test
    @DisplayName("P02–05 禁止联网，第二次看不到上次原件，声明外产物不发布")
    void isolatedAnalysis() {
        AnalysisSandbox analysis = newAnalysis();
        String task = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        ModelFile file = new ModelFile(id, "样本.txt", "text/plain", "五月".getBytes(StandardCharsets.UTF_8));
        List<String> files = List.of("结果.txt");
        String code = """
                import os, socket
                from pathlib import Path
                assert not any(key.startswith(('MYSQL_', 'AGENT_', 'DOCKER_')) for key in os.environ)
                assert not Path('/var/run/docker.sock').exists()
                try:
                    socket.socket()
                except PermissionError:
                    pass
                else:
                    raise RuntimeError('egress')
                Path('结果.txt').write_text(next(iter(inputs.values())).read_text() + '完成')
                """;
        List<Artifact> first = analysis.run(task, code, List.of(file), files, () -> false);
        assertEquals("五月完成", new String(first.getFirst().data(), StandardCharsets.UTF_8));
        String second = """
                from pathlib import Path
                assert not inputs and not list(Path('../input').iterdir())
                assert not Path('结果.txt').exists()
                Path('结果.txt').write_text('新实例')
                """;
        assertEquals("新实例", new String(analysis.run(task, second, List.of(), files, () -> false)
                .getFirst().data(), StandardCharsets.UTF_8));
        assertThrows(ToolFailure.class, () -> analysis.run(task, second + "Path('未申报.txt').touch()",
                List.of(), files, () -> false));
    }
}
