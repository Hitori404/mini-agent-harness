package com.xq.miniagent.example;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * mini-agent-harness 的启动类。Spring Boot 从该类所在的包开始扫描应用组件。
 */
@SpringBootApplication
public class MiniAgentHarnessApplication {

    /**
     * 启动 Spring Boot 应用和内置 Web 服务。
     *
     * @param args 命令行传入的启动参数，例如 --server.port=8081
     */
    public static void main(String[] args) {
        SpringApplication.run(MiniAgentHarnessApplication.class, args);
    }

}
