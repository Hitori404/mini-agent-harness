package com.xq.miniagent;

import com.xq.miniagent.agent.ResumableAgent;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.session.mapper.SessionMapper;
import com.xq.miniagent.task.convert.TaskConverter;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.task.service.TaskService;
import lombok.RequiredArgsConstructor;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.LocalCacheScope;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestConstructor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 校验 Spring 组装，无需访问本机数据库。 */
@SpringBootTest(properties = {"spring.sql.init.mode=never", "agent.scheduling=false"})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
class MiniAgentHarnessApplicationTest {
    private final ApplicationContext context;
    private final SqlSessionFactory sqlSessionFactory;

    @Test
    @DisplayName("应用按接口装配任务服务，原有 Bean 名仍指向共享的 Agent 和会话存储")
    void loadsApplicationComponents() {
        assertNotNull(context.getBean(TaskService.class));
        assertSame(context.getBean(ResumableAgent.class), context.getBean("CreateAgent"));
        assertSame(context.getBean(SessionStore.class), context.getBean("jdbcSessionStore"));
    }

    @Test
    @DisplayName("MyBatis 加载两组 XML，锁定读取不复用会话缓存，转换器由 MapStruct 提供")
    void loadsPersistenceMappingsWithoutCachingLockedRows() {
        Configuration configuration = sqlSessionFactory.getConfiguration();
        assertTrue(configuration.hasStatement(TaskMapper.class.getName() + ".claim"));
        assertTrue(configuration.hasStatement(SessionMapper.class.getName() + ".upsert"));
        assertSame(LocalCacheScope.STATEMENT, configuration.getLocalCacheScope());
        assertFalse(configuration.isCacheEnabled());
        assertFalse(configuration.hasMapper(TaskConverter.class));
        assertNotNull(context.getBean(TaskConverter.class));
    }
}
