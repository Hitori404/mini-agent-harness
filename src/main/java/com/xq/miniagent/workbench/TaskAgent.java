package com.xq.miniagent.workbench;

import com.xq.miniagent.agent.AgentOptions;
import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.ReActAgent;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.model.OpenAiChatModel;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.RunResourceProvider;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import com.xq.miniagent.workbench.mapper.ModelMapper.Stored;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;

/** 只为调度器已领取的任务选择模型，独立执行器和直接 Java 调用沿用原有配置。 */
@Component
public class TaskAgent {
    private final ReActAgent startup;
    private final ModelMapper models;
    private final ModelVault vault;
    private final ObjectMapper json;
    private final SessionStore sessions;
    private final BigDecimal inputPrice;
    private final BigDecimal outputPrice;

    /** 接收启动时的共享 Agent 与原有单价，工作台只覆盖服务、模型标识、密钥与输入容量。 */
    public TaskAgent(ReActAgent startup, ModelMapper models, ModelVault vault, ObjectMapper json, SessionStore sessions,
                     @Value("${agent.input-price}") BigDecimal inputPrice,
                     @Value("${agent.output-price}") BigDecimal outputPrice) {
        this.startup = startup;
        this.models = models;
        this.vault = vault;
        this.json = json;
        this.sessions = sessions;
        this.inputPrice = inputPrice;
        this.outputPrice = outputPrice;
    }

    /** 未结束任务阻止模型变更。暂停、失败及正常结束都释放本次客户端，恢复时继续使用相同配置。 */
    public RunState resumeWithResources(AgentRequest request, String taskId, CheckpointStore checkpoints,
                                        RunResourceProvider resources) {
        String id = models.current().id();
        if (ModelVault.STARTUP.equals(id)) {
            checkTarget(request.sessionId(), vault.startup().url());
            return startup.resumeWithResources(request, taskId, checkpoints, resources);
        }
        Stored profile = models.find(id);
        if (profile == null) {
            throw new IllegalStateException("当前模型配置不可用。");
        }
        checkTarget(request.sessionId(), profile.url());
        AgentOptions options = new AgentOptions(profile.contextTokens(), inputPrice, outputPrice);
        try (OpenAiChatModel model = new OpenAiChatModel(json, profile.url(), profile.model(), vault.decrypt(profile))) {
            ReActAgent agent = new ReActAgent(model, sessions, resources, options);
            return agent.resumeWithResources(request, taskId, checkpoints, resources);
        }
    }

    /** 重启时若部署参数绕开在线切换发生变化，在打开任何资源之前阻止发往新地址。 */
    private void checkTarget(String sessionId, String endpoint) {
        String accepted = models.acceptedEndpoint(sessionId);
        if (accepted != null && !accepted.equals(ModelVault.hash(endpoint))) {
            throw new IllegalStateException("模型服务与任务受理目标不符。");
        }
    }
}
