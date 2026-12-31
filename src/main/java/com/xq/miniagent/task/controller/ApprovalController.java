package com.xq.miniagent.task.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.common.logging.TraceContext;
import com.xq.miniagent.task.TaskRecord;
import com.xq.miniagent.task.convert.TaskConverter;
import com.xq.miniagent.task.dto.ApprovalDecisionDTO;
import com.xq.miniagent.task.service.ApprovalService;
import com.xq.miniagent.task.vo.ApprovalVO;
import com.xq.miniagent.task.vo.TaskVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 审批接口沿用任务的个人鉴权和扁平响应。管理凭据不能代替所有者。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/agent/tasks/{taskId}/approvals")
public class ApprovalController {
    private final CallerCredentials credentials;
    private final ApprovalService approvals;
    private final TaskConverter converter;

    /** 按申请顺序列出摘要，失权时不透露任务是否存在。 */
    @GetMapping
    public List<ApprovalVO> list(@PathVariable String taskId,
                                 @RequestHeader(value = "X-API-Key", defaultValue = "") String key) {
        return approvals.list(taskId, credentials.authenticate(key));
    }

    /** 读取本人指定申请，禁止缓存可能含有文件原文的预览。 */
    @GetMapping("/{approvalId}")
    public ResponseEntity<ApprovalVO> get(@PathVariable String taskId, @PathVariable String approvalId,
                                          @RequestHeader(value = "X-API-Key", defaultValue = "") String key) {
        ApprovalVO detail = approvals.get(taskId, approvalId, credentials.authenticate(key));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail);
    }

    /** 处理当前有效审批并返回任务状态，重复决定返回冲突。 */
    @PostMapping("/{approvalId}/decision")
    public TaskVO decide(@PathVariable String taskId, @PathVariable String approvalId,
                         @RequestHeader(value = "X-API-Key", defaultValue = "") String key,
                         @Valid @RequestBody ApprovalDecisionDTO request) {
        TaskRecord result = approvals.decide(taskId, approvalId, credentials.authenticate(key), request);
        return converter.toVO(result, TraceContext.traceId());
    }
}
