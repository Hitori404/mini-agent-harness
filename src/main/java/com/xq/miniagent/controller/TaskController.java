package com.xq.miniagent.controller;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.task.TaskConflict;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.TaskRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.annotation.RequestScope;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.NoSuchElementException;
import java.util.UUID;

/** 为每次 HTTP 请求分配独立的追踪编号，校验凭据后才访问任务。 */
@RestController
@RequestScope
@RequestMapping("/agent")
public class TaskController {
    private final String traceId = UUID.randomUUID().toString();
    private final TaskRepository tasks;
    private final ObjectMapper mapper;
    private final String apiKey;
    private final String adminKey;

    /** 注入任务存储 tasks、响应转换器 mapper 及分离的普通密钥 apiKey 和管理密钥 adminKey。 */
    public TaskController(TaskRepository tasks, ObjectMapper mapper,
                          @Value("${agent.api-key}") String apiKey, @Value("${agent.admin-key}") String adminKey) {
        this.tasks = tasks;
        this.mapper = mapper;
        this.apiKey = apiKey;
        this.adminKey = adminKey;
    }

    /** 用 credential 校验普通调用权限，按 key 异步受理 request。 */
    @PostMapping("/tasks")
    public ResponseEntity<?> Submit(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                                    @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                    @RequestBody AgentRequest request) {
        Authorize(credential, apiKey);
        if (key == null) {
            throw new IllegalArgumentException("异步请求需要 Idempotency-Key。");
        }
        TaskRecord task = tasks.Submit(request, key);
        return ResponseEntity.status(task.Terminal() ? 200 : 202).body(View(task));
    }

    /** 验证 credential，返回 taskId 的公开状态和已有结果。 */
    @GetMapping("/tasks/{taskId}")
    public ObjectNode Query(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                            @PathVariable String taskId) {
        Authorize(credential, apiKey);
        return View(tasks.Get(taskId));
    }

    /** 使用服务端 expected 校验 credential。未配置凭据或两角色密钥相同时禁止访问。 */
    private void Authorize(String credential, String expected) {
        if (expected.isBlank() || apiKey.equals(adminKey)
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        credential.getBytes(StandardCharsets.UTF_8))) {
            throw new SecurityException();
        }
    }

    /** 只返回 task 的公开字段，隐藏请求内容和检查点。 */
    private ObjectNode View(TaskRecord task) {
        ObjectNode view = mapper.createObjectNode();
        if (task.resultJson() != null) {
            view.setAll((ObjectNode) mapper.readTree(task.resultJson()));
        }
        view.put("taskId", task.taskId()).put("sessionId", task.sessionId()).put("traceId", traceId)
                .put("sequenceNo", task.sequenceNo()).put("status", task.status()).put("phase", task.phase());
        if (task.errorMessage() != null) {
            view.put("error", task.errorMessage());
        }
        return view;
    }

    /** 将可预期的请求异常 exception 映射为状态码，不返回凭据或数据库信息。 */
    @ExceptionHandler({TaskConflict.class, NoSuchElementException.class, SecurityException.class,
            IllegalArgumentException.class})
    public ResponseEntity<?> Error(RuntimeException exception) {
        int status = 400;
        String error = "请求参数无效。";
        if (exception instanceof SecurityException) {
            status = 401;
            error = "调用凭据无效。";
        } else if (exception instanceof NoSuchElementException) {
            status = 404;
            error = "任务不存在。";
        } else if (exception instanceof TaskConflict) {
            status = 409;
            error = exception.getMessage();
        }
        return ResponseEntity.status(status).body(mapper.createObjectNode().put("traceId", traceId).put("error", error));
    }
}
