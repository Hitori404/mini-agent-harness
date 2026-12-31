package com.xq.miniagent.task.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.GlobalExceptionHandler;
import com.xq.miniagent.common.logging.RequestTraceFilter;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.TaskSubmission;
import com.xq.miniagent.task.convert.TaskConverter;
import com.xq.miniagent.task.enums.TaskErrorCode;
import com.xq.miniagent.task.service.ResolutionService;
import com.xq.miniagent.task.service.TaskService;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 不访问数据库，使用真实的转换器、凭据校验、请求追踪和异常处理验证 HTTP 兼容性。 */
@SpringBootTest(properties = {"spring.sql.init.mode=never", "agent.scheduling=false"})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@RequiredArgsConstructor
class TaskControllerTest {
    private static final String KEY = "X-API-Key";
    private static final String BODY = """
            {"sessionId":"s","message":"问题"}
            """;

    private final TaskConverter converter;
    private final RequestTraceFilter filter;
    private final GlobalExceptionHandler advice;
    private final TaskService tasks = mock(TaskService.class);
    private final ResolutionService resolutions = mock(ResolutionService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        CallerCredentials credentials = new CallerCredentials("alice=personal", "admin", "disabled");
        TaskController controller = new TaskController(tasks, resolutions, converter, credentials);
        mvc = MockMvcBuilders.standaloneSetup(controller).addFilters(filter).setControllerAdvice(advice).build();
    }

    @Test
    @DisplayName("可解析请求先验证身份，非法会话和空消息不能触发任务服务")
    void rejectsInvalidFieldsAfterCheckingCredentials() throws Exception {
        String bad = """
                {"sessionId":"../s","message":" "}
                """;
        mvc.perform(post("/agent/tasks").contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.traceId").isNotEmpty());
        mvc.perform(post("/agent/tasks").header(KEY, "personal").contentType(MediaType.APPLICATION_JSON).content(bad))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("请求参数无效。"));
        mvc.perform(post("/agent/run").header(KEY, "personal").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.traceId").isNotEmpty());
        verifyNoInteractions(tasks);
        assertNull(TraceContext.traceId());
    }

    @Test
    @DisplayName("查询成功回答只暴露允许字段，存储中的原始标识和未知字段不能注入公开响应")
    void exposesOnlyWhitelistedResultFields() throws Exception {
        String json = """
                {"traceId":"first","sessionId":"forged","reply":"完成","steps":["调用模型"],
                 "inputTokens":12,"outputTokens":3,"estimated":false,"cost":null,
                 "checkpoint":"private","extra":"private"}
                """;
        when(tasks.getOwned("task", "alice")).thenReturn(task("SUCCEEDED", json, null));
        try (TraceContext ignored = TraceContext.forTask("outside", null)) {
            mvc.perform(get("/agent/tasks/task").header(KEY, "personal").header("traceId", "incoming"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.traceId").value(not("first")))
                    .andExpect(jsonPath("$.traceId").value(not("outside")))
                    .andExpect(jsonPath("$.traceId").value(not("incoming")))
                    .andExpect(jsonPath("$.sessionId").value("s"))
                    .andExpect(jsonPath("$.reply").value("完成"))
                    .andExpect(jsonPath("$.inputTokens").value(12))
                    .andExpect(jsonPath("$.cost").hasJsonPath())
                    .andExpect(jsonPath("$.nextRetryAt").doesNotHaveJsonPath())
                    .andExpect(content().string(not(containsString("private"))));
            assertEquals("outside", TraceContext.traceId());
        }
    }

    @Test
    @DisplayName("同步等待中的参数失败返回 400，重复提交同一终态返回 200")
    void distinguishesInitialAndRepeatedFailure() throws Exception {
        TaskRecord failed = task("FAILED", null, "INVALID");
        when(tasks.run(any(), isNull(), anyString(), eq("alice"), isNull()))
                .thenReturn(new TaskSubmission(failed, true), new TaskSubmission(failed, false));
        mvc.perform(post("/agent/run").header(KEY, "personal").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureKind").doesNotHaveJsonPath());
        mvc.perform(post("/agent/run").header(KEY, "personal").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
    }

    @Test
    @DisplayName("重试中的任务返回 202 并保留微秒日期格式，不附加结果或错误包装")
    void preservesRetryFields() throws Exception {
        when(tasks.submit(any(), eq("key"), anyString(), eq("alice"), isNull()))
                .thenReturn(new TaskSubmission(task("PENDING", null, null), false));
        mvc.perform(post("/agent/tasks").header(KEY, "personal").header("Idempotency-Key", "key")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.nextRetryAt").value("2026-01-01T00:00:00.123456"))
                .andExpect(jsonPath("$.result").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.error").doesNotHaveJsonPath());
    }

    @Test
    @DisplayName("人工核实只接受管理凭据，普通调用者不能触发业务核实")
    void rejectsNonAdminResolution() throws Exception {
        mvc.perform(post("/agent/tasks/task/resolve").header(KEY, "personal")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(resolutions);
    }

    @Test
    @DisplayName("业务冲突保留公开说明，未知异常响应不包含原始消息")
    void hidesInternalFailures() throws Exception {
        when(tasks.cancel("task", "alice")).thenThrow(new BusinessException(TaskErrorCode.NOT_CANCELLABLE));
        mvc.perform(post("/agent/tasks/task/cancel").header(KEY, "personal"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("只能取消首次执行前的排队任务。"));
        when(tasks.getOwned("task", "alice")).thenThrow(new IllegalStateException("private"));
        mvc.perform(get("/agent/tasks/task").header(KEY, "personal").queryParam("key", "private"))
                .andExpect(status().isInternalServerError()).andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.path").value("/agent/tasks/task"))
                .andExpect(content().string(not(containsString("private"))));
    }

    private TaskRecord task(String status, String result, String kind) {
        return new TaskRecord("task", "first", "s", 1, status, "CALL_MODEL", "private", result,
                kind == null ? null : "参数无效", kind, false, 1,
                LocalDateTime.of(2026, 1, 1, 0, 0, 0, 123_456_000));
    }
}
