package com.xq.miniagent.task;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.agent.RunState;
import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.model.ChatMessage;
import com.xq.miniagent.model.ModelReply;
import com.xq.miniagent.model.OpenAiChatModel;
import com.xq.miniagent.task.mapper.TaskMapper;
import com.xq.miniagent.workbench.mapper.ModelMapper;
import com.xq.miniagent.workbench.service.AnalysisService;
import com.xq.miniagent.workbench.service.AttachmentService;
import com.xq.miniagent.workbench.service.ConnectorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 验证流式正文在模型调用结束与任务提交之间的可见范围。 */
class AnswerHubTest {
    private final RunState state = mock(RunState.class);
    private final OpenAiChatModel model = mock(OpenAiChatModel.class);
    private AnswerHub hub;

    @BeforeEach
    void prepare() {
        ObjectMapper json = new ObjectMapper();
        CallerCredentials credentials = new CallerCredentials("", "", "");
        CheckpointCodec codec = mock(CheckpointCodec.class);
        when(codec.newFilter()).thenAnswer(call -> credentials.visibleText(json, List.of()));
        ModelMapper models = mock(ModelMapper.class);
        when(models.current()).thenReturn(new ModelMapper.State("test", 1));
        when(models.find("test")).thenReturn(new ModelMapper.Stored("test", "test", "http://localhost",
                "test", 4096, null, true, false, false, false));
        TaskMapper tasks = mock(TaskMapper.class);
        when(tasks.getTask("task")).thenReturn(mock(TaskRecord.class));
        when(state.taskId()).thenReturn("task");
        when(state.step()).thenReturn(3);
        when(state.attempt()).thenReturn(2);
        when(state.request()).thenReturn(new AgentRequest("session", "问题", null));
        hub = new AnswerHub(codec, models, tasks, json, mock(AttachmentService.class),
                mock(AnalysisService.class), mock(ConnectorService.class));
    }

    @Test
    @DisplayName("流式模型正常返回后停止请求仍能读取正文，提交后释放预览")
    void keepsPreviewUntilRelease() {
        when(model.complete(any(), any(), any(), any())).thenAnswer(call -> {
            Consumer<String> visible = call.getArgument(3);
            visible.accept("完整");
            visible.accept("回答");
            return new ModelReply(ChatMessage.Text("assistant", "完整回答"), 2, 2, false);
        });

        hub.call(state, model);
        assertEquals(new AnswerHub.Snapshot(3, 2, "完整回答", false), hub.snapshot("task"));
        hub.release("task");
        assertEquals(new AnswerHub.Snapshot(0, 0, "", false), hub.snapshot("task"));
    }

    @Test
    @DisplayName("流式模型断流时立即清空已经可见的部分正文")
    void clearsPreviewOnFailure() {
        when(model.complete(any(), any(), any(), any())).thenAnswer(call -> {
            Consumer<String> visible = call.getArgument(3);
            visible.accept("部分回答");
            assertEquals("部分回答", hub.snapshot("task").text());
            throw new IllegalStateException("断流");
        });

        assertThrows(IllegalStateException.class, () -> hub.call(state, model));
        assertEquals(new AnswerHub.Snapshot(0, 0, "", false), hub.snapshot("task"));
    }
}
