package com.xq.miniagent.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

/** 仅扫描数据库访问接口，避免将 MapStruct 转换器注册为 MyBatis 代理。 */
@Configuration(proxyBeanMethods = false)
@MapperScan({"com.xq.miniagent.session.mapper", "com.xq.miniagent.task.mapper",
        "com.xq.miniagent.sandbox.mapper", "com.xq.miniagent.workbench.mapper"})
public class PersistenceConfiguration {
}
