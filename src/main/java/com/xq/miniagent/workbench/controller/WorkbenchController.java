package com.xq.miniagent.workbench.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.workbench.dto.ProfileDTO;
import com.xq.miniagent.workbench.dto.SearchDTO;
import com.xq.miniagent.workbench.dto.SessionEditDTO;
import com.xq.miniagent.workbench.service.ConversationService;
import com.xq.miniagent.workbench.service.ModelService;
import com.xq.miniagent.workbench.vo.WorkspaceVO;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Conversation;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Destination;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Hit;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Profile;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Session;
import com.xq.miniagent.workbench.vo.WorkspaceVO.Settings;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** 复用个人请求头，不建立登录会话。所有查询和操作均使用服务端识别的调用者编号。 */
@RestController
@RequestMapping("/agent/workbench")
@RequiredArgsConstructor
public class WorkbenchController {
    private static final String KEY = "X-API-Key";
    private final CallerCredentials credentials;
    private final ConversationService conversations;
    private final ModelService models;

    /** 获取当前身份可以使用的能力，凭据无效返回 401。 */
    @GetMapping
    public Result<WorkspaceVO> workspace(@RequestHeader(value = KEY, defaultValue = "") String key) {
        return Result.ok(conversations.workspace(credentials.authenticate(key)));
    }

    /** 返回本人的活动与归档会话。 */
    @GetMapping("/sessions")
    public Result<List<Session>> sessions(@RequestHeader(value = KEY, defaultValue = "") String key) {
        return Result.ok(conversations.sessions(credentials.authenticate(key)));
    }

    /** 查询本人任务和记忆，after 为排他的受理序号，默认从第一条开始。 */
    @GetMapping("/sessions/{id}")
    public Result<Conversation> conversation(@RequestHeader(value = KEY, defaultValue = "") String key,
                                             @PathVariable String id, @RequestParam(defaultValue = "0") long after) {
        return Result.ok(conversations.conversation(credentials.authenticate(key), id, after));
    }

    /** 更新本人的会话标题、置顶或归档，忙时归档返回 409。 */
    @PostMapping("/sessions/{id}")
    public Result<Void> edit(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String id,
                             @Valid @RequestBody SessionEditDTO request) {
        conversations.edit(credentials.authenticate(key), id, request);
        return Result.ok(null);
    }

    /** 按非空关键词定位本人的标题、提问和回答，不触发执行。 */
    @PostMapping("/search")
    public Result<List<Hit>> search(@RequestHeader(value = KEY, defaultValue = "") String key,
                                    @Valid @RequestBody SearchDTO request) {
        return Result.ok(conversations.search(credentials.authenticate(key), request.query()));
    }

    /** 返回当前会话需要确认的目标地址，不提交任务。 */
    @GetMapping("/sessions/{id}/destination")
    public Result<Destination> destination(@RequestHeader(value = KEY, defaultValue = "") String key,
                                           @PathVariable String id) {
        return Result.ok(models.destination(credentials.authenticate(key), id));
    }

    /** 仅指定管理者可查询脱敏配置和全局忙闲标志。 */
    @GetMapping("/models")
    public Result<Settings> settings(@RequestHeader(value = KEY, defaultValue = "") String key) {
        return Result.ok(models.settings(credentials.authenticate(key)));
    }

    /** 新增配置，空闲且已授权时返回不带凭据的配置。 */
    @PostMapping("/models")
    @ResponseStatus(HttpStatus.CREATED)
    public Result<Profile> create(@RequestHeader(value = KEY, defaultValue = "") String key,
                                  @Valid @RequestBody ProfileDTO request) {
        return Result.ok(models.save(credentials.authenticate(key), null, request));
    }

    /** 更新指定配置，改变服务地址需提供独立密钥。 */
    @PostMapping("/models/{id}")
    public Result<Profile> update(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String id,
                                  @Valid @RequestBody ProfileDTO request) {
        return Result.ok(models.save(credentials.authenticate(key), id, request));
    }

    /** 空闲时切换当前模型，已有未完成任务时返回 409。 */
    @PostMapping("/models/{id}/activate")
    public Result<Void> activate(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String id) {
        models.activate(credentials.authenticate(key), id);
        return Result.ok(null);
    }
}
