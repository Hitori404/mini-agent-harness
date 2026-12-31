package com.xq.miniagent.task.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.exception.BusinessException;
import com.xq.miniagent.common.exception.CommonErrorCode;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.TaskSubmission;
import com.xq.miniagent.task.convert.TaskConverter;
import com.xq.miniagent.task.dto.ResolutionDTO;
import com.xq.miniagent.task.dto.TaskCreateDTO;
import com.xq.miniagent.task.service.ResolutionService;
import com.xq.miniagent.task.service.TaskService;
import com.xq.miniagent.task.vo.TaskHistoryVO;
import com.xq.miniagent.task.vo.TaskStepsVO;
import com.xq.miniagent.task.vo.TaskVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 绑定任务 HTTP 协议。先核验调用凭据，再由服务校验请求内容和任务归属。 */
@RestController
@RequestMapping("/agent")
@RequiredArgsConstructor
public class TaskController {
    private static final String CREDENTIAL_HEADER = "X-API-Key";
    private static final String IDEMPOTENCY_HEADER = "Idempotency-Key";

    private final TaskService tasks;
    private final ResolutionService resolutions;
    private final TaskConverter converter;
    private final CallerCredentials credentials;

    /** 异步受理必须提供幂等键，返回已结束的历史任务时为 200，否则为 202。 */
    @PostMapping("/tasks")
    public ResponseEntity<TaskVO> submit(
            @RequestHeader(value = CREDENTIAL_HEADER, defaultValue = "") String credential,
            @RequestHeader(value = IDEMPOTENCY_HEADER, required = false) String key,
            @Valid @RequestBody TaskCreateDTO request, BindingResult validation) {
        String caller = authenticateSubmission(credential, validation);
        return response(tasks.submit(converter.toRequest(request), key, TraceContext.traceId(), caller,
                request.modelConfirmation()));
    }

    /** 允许省略幂等键。只在本次等待期间出现明确失败时按原协议返回 400 或 502。 */
    @PostMapping("/run")
    public ResponseEntity<TaskVO> run(
            @RequestHeader(value = CREDENTIAL_HEADER, defaultValue = "") String credential,
            @RequestHeader(value = IDEMPOTENCY_HEADER, required = false) String key,
            @Valid @RequestBody TaskCreateDTO request, BindingResult validation) {
        String caller = authenticateSubmission(credential, validation);
        return response(tasks.run(converter.toRequest(request), key, TraceContext.traceId(), caller,
                request.modelConfirmation()));
    }

    /** 返回个人任务的当前进度和已有结果。 */
    @GetMapping("/tasks/{taskId}")
    public TaskVO getTask(@RequestHeader(value = CREDENTIAL_HEADER, defaultValue = "") String credential,
                          @PathVariable String taskId) {
        return view(tasks.getOwned(taskId, credentials.authenticate(credential)));
    }

    /** 返回本人的任务步骤，保留步骤和尝试的发生顺序。 */
    @GetMapping("/tasks/{taskId}/steps")
    public TaskStepsVO listSteps(@RequestHeader(value = CREDENTIAL_HEADER, defaultValue = "") String credential,
                                 @PathVariable String taskId) {
        String caller = credentials.authenticate(credential);
        return new TaskStepsVO(TraceContext.traceId(), taskId, tasks.listSteps(taskId, caller));
    }

    /** 按开区间游标 after 读取当前调用者的会话历史，默认每页 20 项。 */
    @GetMapping("/sessions/{sessionId}/tasks")
    public TaskHistoryVO listHistory(
            @RequestHeader(value = CREDENTIAL_HEADER, defaultValue = "") String credential,
            @PathVariable String sessionId, @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "20") int limit) {
        String caller = credentials.authenticate(credential);
        List<TaskVO> page = tasks.listHistory(sessionId, after, limit, caller).stream().map(this::view).toList();
        return new TaskHistoryVO(TraceContext.traceId(), page);
    }

    /** 取消尚未领取或等待本人审批的任务，等待重试和执行中返回冲突。 */
    @PostMapping("/tasks/{taskId}/cancel")
    public TaskVO cancel(@RequestHeader(value = CREDENTIAL_HEADER, defaultValue = "") String credential,
                         @PathVariable String taskId) {
        return view(tasks.cancel(taskId, credentials.authenticate(credential)));
    }

    /** 仅使用独立管理凭据核实指定尝试，返回处理后的公开状态。 */
    @PostMapping("/tasks/{taskId}/resolve")
    public TaskVO resolve(@RequestHeader(value = CREDENTIAL_HEADER, defaultValue = "") String credential,
                          @PathVariable String taskId, @Valid @RequestBody ResolutionDTO resolution) {
        credentials.requireAdmin(credential);
        return view(resolutions.resolve(taskId, resolution));
    }

    /** 保留校验顺序。可解析的 JSON 先返回凭据错误，语法损坏则由参数绑定阶段返回 400。 */
    private String authenticateSubmission(String credential, BindingResult validation) {
        String caller = credentials.authenticate(credential);
        if (validation.hasErrors()) {
            throw new BusinessException(CommonErrorCode.INVALID_ARGUMENT);
        }
        return caller;
    }

    private ResponseEntity<TaskVO> response(TaskSubmission submission) {
        TaskRecord task = submission.task();
        HttpStatus status = task.isTerminal() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        if (submission.failedDuringWait()) {
            status = "INVALID".equals(task.failureKind()) ? HttpStatus.BAD_REQUEST : HttpStatus.BAD_GATEWAY;
        }
        return ResponseEntity.status(status).body(view(task));
    }

    private TaskVO view(TaskRecord task) {
        return converter.toVO(task, TraceContext.traceId());
    }
}
