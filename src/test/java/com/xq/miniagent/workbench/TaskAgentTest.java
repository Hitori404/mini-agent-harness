package com.xq.miniagent.workbench;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.CheckpointStore;
import com.xq.miniagent.agent.ReActAgent;
import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.session.SessionStore;
import com.xq.miniagent.tool.RunResourceProvider;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 模拟部署重启时修改启动地址，检查受理时的会话目标仍约束已领取的任务。 */
class TaskAgentTest {
    @Test
    @DisplayName("启动地址与已受理地址不同，恢复任务前停止，不加载历史也不调用模型和工具")
    void refusesChangedStartupEndpoint() {
        ModelMapper models = mock(ModelMapper.class);
        when(models.current()).thenReturn(new ModelMapper.State(ModelVault.STARTUP, 0));
        when(models.acceptedEndpoint("old")).thenReturn(ModelVault.hash("https://old.example.org/chat"));
        ModelVault vault = new ModelVault(models, new CallerCredentials("", "", ""), "",
                "https://new.example.org/chat", "model", 8192, "");
        ReActAgent startup = mock(ReActAgent.class);
        SessionStore sessions = mock(SessionStore.class);
        RunResourceProvider resources = mock(RunResourceProvider.class);
        CheckpointStore checkpoints = mock(CheckpointStore.class);
        TaskAgent agent = new TaskAgent(startup, models, vault, mock(ObjectMapper.class),
                sessions, BigDecimal.ZERO, BigDecimal.ZERO);

        AgentRequest request = new AgentRequest("old", "继续", null);
        assertThrows(IllegalStateException.class,
                () -> agent.resumeWithResources(request, "task", checkpoints, resources));
        verifyNoInteractions(startup, sessions, resources, checkpoints);
    }
}
