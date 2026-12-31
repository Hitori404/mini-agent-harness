package com.xq.miniagent.workbench.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.workbench.dto.ConnectorDTO;
import com.xq.miniagent.workbench.service.ConnectorService;
import com.xq.miniagent.workbench.service.ConnectorService.View;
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

/** 目录查询与管理入口，普通选择器仅查看可用版本。 */
@RestController
@RequestMapping("/agent/workbench/connectors")
@RequiredArgsConstructor
public class ConnectorController {
    private static final String KEY = "X-API-Key";
    private final CallerCredentials credentials;
    private final ConnectorService service;

    /** 本人可用服务；管理视图需额外权限。 */
    @GetMapping
    public Result<List<View>> list(@RequestHeader(value = KEY, defaultValue = "") String key,
                                   @RequestParam(defaultValue = "false") boolean manage) {
        return Result.ok(service.list(credentials.authenticate(key), manage));
    }

    /** 新建独立服务，返回不含凭据的配置。 */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<View> create(@RequestHeader(value = KEY, defaultValue = "") String key,
                               @Valid @RequestBody ConnectorDTO dto) {
        return Result.ok(service.save(credentials.authenticate(key), null, dto));
    }

    /** 编辑或停用指定服务，撤销旧版本。 */
    @PostMapping("/{id}")
    public Result<View> edit(@RequestHeader(value = KEY, defaultValue = "") String key, @PathVariable String id,
                             @Valid @RequestBody ConnectorDTO dto) {
        return Result.ok(service.save(credentials.authenticate(key), id, dto));
    }

    /** 按版本测试连接，只发现工具原名。 */
    @PostMapping("/{revision}/test")
    public Result<List<String>> test(@RequestHeader(value = KEY, defaultValue = "") String key,
                                     @PathVariable String revision) {
        return Result.ok(service.test(credentials.authenticate(key), revision));
    }
}
