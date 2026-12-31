package com.xq.miniagent.workbench.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.convert.TaskConverter;
import com.xq.miniagent.task.service.StopService;
import com.xq.miniagent.task.vo.TaskVO;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 所有者停止入口，保持旧取消协议独立。 */
@RestController
@RequiredArgsConstructor
public class StopController {
    private final CallerCredentials credentials;
    private final StopService stops;
    private final TaskConverter converter;

    /** 幂等停止本人任务。结算中返回 202，已有终态返回 200，未获授权时隐藏任务。 */
    @PostMapping("/agent/tasks/{taskId}/stop")
    public ResponseEntity<Result<TaskVO>> stop(@PathVariable String taskId,
            @RequestHeader(value = "X-API-Key", defaultValue = "") String key) {
        TaskRecord task = stops.stop(taskId, credentials.authenticate(key));
        return ResponseEntity.status(task.isTerminal() ? 200 : 202)
                .body(Result.ok(converter.toVO(task, TraceContext.traceId())));
    }
}
