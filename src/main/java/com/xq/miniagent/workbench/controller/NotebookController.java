package com.xq.miniagent.workbench.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.workbench.dto.NotebookDTO.Plan;
import com.xq.miniagent.workbench.dto.NotebookDTO.Preference;
import com.xq.miniagent.workbench.mapper.NotebookMapper.Entry;
import com.xq.miniagent.workbench.service.NotebookService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 管理个人记忆与任务计划。个人凭据从请求头传入。 */
@RestController
@RequestMapping("/agent/workbench")
@RequiredArgsConstructor
public class NotebookController {
    private static final String KEY = "X-API-Key";
    private final CallerCredentials credentials;
    private final NotebookService service;

    /** 列出本人的全部记忆。 */
    @GetMapping("/memory")
    public Result<List<Entry>> list(@RequestHeader(value = KEY, defaultValue = "") String key) {
        return Result.ok(service.list(credentials.authenticate(key)));
    }

    /** 新增一条偏好并返回编号。 */
    @PostMapping("/memory")
    @ResponseStatus(HttpStatus.CREATED)
    public Result<String> create(@RequestHeader(value = KEY, defaultValue = "") String key,
                                 @Valid @RequestBody Preference preference) {
        return Result.ok(service.save(credentials.authenticate(key), null, preference));
    }

    /** 修改本人已有记忆，包含关闭或重新启用。 */
    @PostMapping("/memory/{id}")
    public Result<String> edit(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String id,
                               @Valid @RequestBody Preference preference) {
        return Result.ok(service.save(credentials.authenticate(key), id, preference));
    }

    /** 删除本人选择的记忆。 */
    @PostMapping("/memory/{id}/remove")
    public Result<Void> remove(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String id) {
        service.remove(credentials.authenticate(key), id);
        return Result.ok(null);
    }

    /** 获取指定任务的计划。 */
    @GetMapping("/plans/{task}")
    public Result<Plan> plan(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String task) {
        return Result.ok(service.plan(credentials.authenticate(key), task));
    }

    /** 本人调整进度，不改变任务状态。 */
    @PostMapping("/plans/{task}")
    public Result<Void> update(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String task,
                               @Valid @RequestBody Plan plan) {
        service.update(credentials.authenticate(key), task, plan);
        return Result.ok(null);
    }
}
