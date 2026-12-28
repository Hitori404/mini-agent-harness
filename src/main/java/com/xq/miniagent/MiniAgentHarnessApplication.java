package com.xq.miniagent;

import com.xq.miniagent.executor.ExecutorCommand;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.io.PrintStream;
import java.util.Arrays;

/**
 * mini-agent-harness 的启动类。Spring Boot 从该类所在的包开始扫描应用组件。
 */
@SpringBootApplication
public class MiniAgentHarnessApplication {

    /**
     * 使用 --executor 时仅运行一项任务，其他情况启动 Spring Boot 应用。
     *
     * @param args 命令行传入的启动参数，例如 --server.port=8081
     */
    public static void main(String[] args) {
        if (Arrays.asList(args).contains("--executor")) {
            PrintStream output = System.out;
            System.setOut(System.err);
            int code = ExecutorCommand.Run(args, System.in, output);
            if (code != 0) {
                System.exit(code);
            }
            return;
        }
        SpringApplication.run(MiniAgentHarnessApplication.class, args);
    }

}
