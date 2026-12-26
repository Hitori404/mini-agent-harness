package com.xq.miniagent.controller;

import com.xq.miniagent.agent.AgentRequest;
import com.xq.miniagent.task.TaskConflict;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.TaskRepository;
import com.xq.miniagent.task.StepJournal;
import com.xq.miniagent.task.Resolution;
import com.xq.miniagent.task.ResolutionService;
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
    private final StepJournal journal;
    private final ResolutionService resolutions;
    private final ObjectMapper mapper;
    private final String apiKey;
    private final String adminKey;
    private final long waitMillis;
    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(TaskController.class);

    /** 注入任务存储 tasks、响应转换器 mapper 及分离的普通密钥 apiKey 和管理密钥 adminKey。 */
    public TaskController(TaskRepository tasks, ObjectMapper mapper, StepJournal journal, ResolutionService resolutions,
                          @Value("${agent.api-key}") String apiKey, @Value("${agent.admin-key}") String adminKey,
                          @Value("${agent.wait-ms:120000}") long waitMillis) {
        this.waitMillis = waitMillis;
        this.tasks = tasks;
        this.journal = journal;
        this.resolutions = resolutions;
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
        TaskRecord task = Accept(request, key);
        return ResponseEntity.status(task.Terminal() ? 200 : 202).body(View(task));
    }

    /** 验证 credential，返回 taskId 的公开状态和已有结果。 */
    @GetMapping("/tasks/{taskId}")
    public ObjectNode Query(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                            @PathVariable String taskId) {
        Authorize(credential, apiKey);
        return View(tasks.Get(taskId));
    }

    /** 校验 credential，按执行顺序展示 taskId 的所有尝试。 */
    @GetMapping("/tasks/{taskId}/steps")
    public ObjectNode Steps(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                            @PathVariable String taskId) {
        Authorize(credential, apiKey);
        tasks.Get(taskId);
        ObjectNode response = mapper.createObjectNode().put("traceId", traceId).put("taskId", taskId);
        response.set("steps", mapper.valueToTree(journal.Steps(taskId)));
        return response;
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
        view.put("unconfirmedCost", task.unconfirmedCost()).put("retryCount", task.retryCount());
        if ("PENDING".equals(task.status()) && task.retryCount() > 0) {
            view.put("nextRetryAt", task.nextRetryAt().toString());
        }
        if (task.errorMessage() != null) {
            view.put("error", task.errorMessage());
        }
        return view;
    }

    /** 将可预期的请求异常 exception 映射为状态码，不返回凭据或数据库信息。 */
    @ExceptionHandler({TaskConflict.class, NoSuchElementException.class, SecurityException.class,
            IllegalArgumentException.class, org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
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

    /** 接收 request 和可选 key，记录本次请求编号到稳定任务编号的对应关系。 */
    private TaskRecord Accept(AgentRequest request, String key) {
        TaskRecord task = tasks.Submit(request, key, traceId);
        logger.info("traceId={} taskId={} status={}", traceId, task.taskId(), task.status());
        return task;
    }

    /** 校验 credential 后按可选 key 提交 request，在受理事务外等待，超时只结束等待。 */
    @PostMapping("/run")
    public ResponseEntity<?> Run(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                                 @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                 @RequestBody AgentRequest request) {
        Authorize(credential, apiKey);
        TaskRecord task = Accept(request, key);
        boolean alreadyEnded = task.Terminal();
        long start = System.nanoTime();
        long budget = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(waitMillis);
        // 轮询之间不持有数据库连接。人工核实状态立即结束同步等待。
        while (!task.Terminal() && !"UNKNOWN".equals(task.status())) {
            long remaining = budget - (System.nanoTime() - start);
            if (remaining <= 0) {
                break;
            }
            try {
                java.util.concurrent.TimeUnit.NANOSECONDS.sleep(Math.min(remaining, 50_000_000L));
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                break;
            }
            task = tasks.Get(task.taskId());
        }
        int code = task.Terminal() ? 200 : 202;
        if (!alreadyEnded && "FAILED".equals(task.status())) {
            code = "INVALID".equals(task.failureKind()) ? 400 : 502;
        }
        return ResponseEntity.status(code).body(View(task));
    }

    /** 用 credential 验证查询，按 sessionId 和上一页末序号 after 返回最多 limit 项。 */
    @GetMapping("/sessions/{sessionId}/tasks")
    public ObjectNode History(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                              @PathVariable String sessionId, @RequestParam(defaultValue = "0") long after,
                              @RequestParam(defaultValue = "20") int limit) {
        Authorize(credential, apiKey);
        ObjectNode page = mapper.createObjectNode().put("traceId", traceId);
        var items = page.putArray("tasks");
        // 使用单项查询的同一份公开视图，隐藏内部请求和检查点。
        for (TaskRecord task : tasks.History(sessionId, after, limit)) {
            items.add(View(task));
        }
        return page;
    }

    /** 校验 credential，取消尚未执行的 taskId，返回取消结果。 */
    @PostMapping("/tasks/{taskId}/cancel")
    public ObjectNode Cancel(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                             @PathVariable String taskId) {
        Authorize(credential, apiKey);
        return View(tasks.Cancel(taskId));
    }

    /** 只允许管理凭据 credential 提交 taskId 的核实结论 resolution。 */
    @PostMapping("/tasks/{taskId}/resolve")
    public ObjectNode Resolve(@RequestHeader(value = "X-API-Key", defaultValue = "") String credential,
                              @PathVariable String taskId, @RequestBody Resolution resolution) {
        Authorize(credential, adminKey);
        return View(resolutions.Resolve(taskId, resolution));
    }
}
