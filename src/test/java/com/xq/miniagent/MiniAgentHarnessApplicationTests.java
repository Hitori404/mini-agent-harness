package com.xq.miniagent;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** 校验 Spring 组装，无需访问本机数据库。 */
@SpringBootTest(properties = {"spring.sql.init.mode=never", "agent.scheduling=false"})
class MiniAgentHarnessApplicationTests {

    /** 验证示例应用可以加载全部组件。 */
    @Test
    void ContextLoads() {
    }

}
