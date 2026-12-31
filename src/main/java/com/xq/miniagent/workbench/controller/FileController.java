package com.xq.miniagent.workbench.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.tool.ExampleRunResourceProvider.FileHit;
import com.xq.miniagent.workbench.service.FileService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/** 文件名和检索词放入请求体，避免进入 URL 日志。 */
@RestController
@RequestMapping("/agent/workbench/sessions/{session}/files")
@RequiredArgsConstructor
public class FileController {
    private final CallerCredentials credentials;
    private final FileService files;

    /** 空关键词查询目录，非空关键词返回命中行。 */
    @PostMapping
    public Result<List<FileHit>> find(@RequestHeader(value = "X-API-Key", defaultValue = "") String key,
                                      @PathVariable String session, @Valid @RequestBody Search query) {
        return Result.ok(files.find(credentials.authenticate(key), session, query.query() == null ? "" : query.query()));
    }

    /** 读取本人会话的文本，禁止浏览器按 HTML 解析。 */
    @PostMapping("/preview")
    public Result<String> preview(@RequestHeader(value = "X-API-Key", defaultValue = "") String key,
                                  @PathVariable String session, @Valid @RequestBody Selection selection) {
        return Result.ok(files.read(credentials.authenticate(key), session, selection.path()));
    }

    /** 以附件方式交付相同的原文，不在响应头拼接用户提供的文件名。 */
    @PostMapping("/download")
    public ResponseEntity<byte[]> download(@RequestHeader(value = "X-API-Key", defaultValue = "") String key,
                                            @PathVariable String session, @Valid @RequestBody Selection selection) {
        String content = files.read(credentials.authenticate(key), session, selection.path());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment")
                .body(content.getBytes(StandardCharsets.UTF_8));
    }

    /** 字面检索词，可为空。 */
    public record Search(@Size(max = 256) String query) {
    }

    /** 相对文件名。 */
    public record Selection(@NotBlank @Size(max = 1024) String path) {
    }
}
