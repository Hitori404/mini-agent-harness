package com.xq.miniagent.workbench.controller;

import com.xq.miniagent.auth.CallerCredentials;
import com.xq.miniagent.workbench.service.AttachmentService;
import com.xq.miniagent.workbench.service.AttachmentService.Item;
import com.xq.miniagent.workbench.service.AttachmentService.Target;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 原件传输入口，使用个人请求头认证。拒绝把凭据或文件宿主路径放进下载 URL。 */
@RestController
@RequestMapping("/agent/workbench/attachments")
@RequiredArgsConstructor
public class AttachmentController {
    private static final String KEY = "X-API-Key";
    private final CallerCredentials credentials;
    private final AttachmentService files;

    /** 返回发送附件前需核对的当前模型。 */
    @GetMapping("/model")
    public Result<Target> target(@RequestHeader(value = KEY, defaultValue = "") String key) {
        credentials.authenticate(key);
        return Result.ok(files.target());
    }

    /** 上传单个文件的完整原始字节，文件名用 UTF-8 百分号编码。 */
    @PostMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Result<Item> upload(@RequestHeader(value = KEY, defaultValue = "") String key,
                               @RequestHeader(value = "X-File-Name", defaultValue = "") String name,
                               HttpServletRequest request) throws IOException {
        String caller = credentials.authenticate(key);
        return Result.ok(files.upload(caller, URLDecoder.decode(name, StandardCharsets.UTF_8), request.getInputStream()));
    }

    /** 返回会话附件和成果，仅含版本号、展示名和字节数。 */
    @GetMapping("/{session}/versions")
    public Result<List<Item>> list(@RequestHeader(value = KEY, defaultValue = "") String key,
                                   @PathVariable String session) {
        return Result.ok(files.list(credentials.authenticate(key), session));
    }

    /** 二进制下载不做内联展示。 */
    @GetMapping("/{session}/versions/{id}")
    public ResponseEntity<byte[]> download(@RequestHeader(value = KEY, defaultValue = "") String key,
                                           @PathVariable String session, @PathVariable String id) {
        byte[] bytes = files.download(credentials.authenticate(key), session, id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment").header("X-Content-Type-Options", "nosniff")
                .body(bytes);
    }
}
