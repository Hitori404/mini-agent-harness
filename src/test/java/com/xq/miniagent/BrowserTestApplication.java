package com.xq.miniagent;

import com.xq.miniagent.sandbox.SandboxGateway;
import com.xq.miniagent.sandbox.TestSandboxGateway;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 由打包 JAR 的 PropertiesLauncher 仅在浏览器测试时加载，正式 JAR 不包含此类或沙箱替身。 */
public final class BrowserTestApplication {
    private BrowserTestApplication() {
    }

    /** 只允许本机浏览器专用库。复用 HTTP 集成测试的容器替身，其余组件和静态资源来自实际应用。 */
    public static void main(String[] args) throws IOException {
        String database = System.getenv("AGENT_TEST_DB_URL");
        if (database == null || !database.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/mini_agent_harness_test_browser\\w*")) {
            throw new IllegalArgumentException("必须指定本机浏览器专用测试库。");
        }
        SpringApplication application = new SpringApplication(MiniAgentHarnessApplication.class);
        if (!"true".equals(System.getenv("AGENT_TEST_SANDBOX"))) {
            application.addInitializers(context -> ((GenericApplicationContext) context).registerBean(
                    "browserSandbox", SandboxGateway.class, TestSandboxGateway::new, bean -> bean.setPrimary(true)));
        }
        try (ConfigurableApplicationContext context = application.run("--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + database, "--agent.scan-ms=80", "--agent.approval.enabled=true",
                "--agent.events.heartbeat=1s", "--agent.retry-delay-ms=1800")) {
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();
            Files.writeString(Path.of(System.getenv("AGENT_WORKSPACE"), "test-port"), Integer.toString(port));
            // 由测试进程关闭标准输入，确保后台线程、连接池和 HTTP 服务按正常顺序停止。
            System.in.read();
        }
    }
}
