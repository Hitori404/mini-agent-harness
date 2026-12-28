package com.xq.miniagent.config;

import com.xq.miniagent.agent.AgentOptions;
import com.xq.miniagent.agent.ReActAgent;
import com.xq.miniagent.model.ChatModel;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.RunResourceProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

/** 把应用的模型、存储和工具提供者装配成一个共享的 Agent。 */
@Configuration(proxyBeanMethods = false)
public class AgentConfiguration {

    /**
     * 使用配置和接口实现构造执行器。
     * @param chatModel 模型接口实现
     * @param sessionStore 会话存储实现
     * @param resourceProvider 本次任务的资源提供者
     * @param contextTokens 每次请求的输入预算
     * @param inputPrice 每百万输入 Token 单价
     * @param outputPrice 每百万输出 Token 单价
     * @return 负责串行处理同一会话的共享 Agent
     */
    @Bean("CreateAgent")
    public ReActAgent createAgent(ChatModel chatModel, SessionStore sessionStore,
                                  RunResourceProvider resourceProvider,
                                  @Value("${agent.context-tokens}") int contextTokens,
                                  @Value("${agent.input-price}") BigDecimal inputPrice,
                                  @Value("${agent.output-price}") BigDecimal outputPrice) {
        AgentOptions options = new AgentOptions(contextTokens, inputPrice, outputPrice);
        return new ReActAgent(chatModel, sessionStore, resourceProvider, options);
    }
}
