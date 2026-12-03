package com.shownacos.novel.media.controller;

import com.shownacos.common.result.Result;
import com.shownacos.novel.media.dto.MediaSessionLoginRequest;
import com.shownacos.novel.media.dto.MediaSessionSaveRequest;
import com.shownacos.novel.media.dto.MediaSessionVerifyRequest;
import com.shownacos.novel.media.service.MediaAuthService;
import com.shownacos.novel.media.service.MediaSessionService;
import com.shownacos.novel.media.vo.MediaSessionLoginVO;
import com.shownacos.novel.media.vo.MediaSessionVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 站点登录会话：让需要登录才能看的漫画 / 图片资源也能正常解析与下载。
 */
@Tag(name = "站点登录会话")
@RestController
@RequestMapping("/api/media/session")
@RequiredArgsConstructor
public class MediaSessionController {

    private final MediaSessionService sessionService;
    private final MediaAuthService authService;

    @Operation(summary = "已保存的登录会话", description = "列出各站点已保存的 Cookie 会话，只回显摘要")
    @GetMapping
    public Result<List<MediaSessionVO>> list() {
        return Result.success(sessionService.list());
    }

    @Operation(summary = "保存登录 Cookie", description = "粘贴浏览器里登录后的 Cookie，用于访问需要登录的资源")
    @PostMapping
    public Result<MediaSessionVO> save(@Valid @RequestBody MediaSessionSaveRequest request) {
        return Result.success(sessionService.save(
                request.getHost(), request.getCookie(), request.getUserAgent(), request.getNote()));
    }

    @Operation(summary = "删除登录会话", description = "按域名删除已保存的登录态")
    @DeleteMapping
    public Result<Void> remove(@RequestParam("host") String host) {
        sessionService.remove(host);
        return Result.success(null);
    }

    @Operation(summary = "账号登录", description = "提交站点登录表单并保存 Cookie，适用于传统表单登录站点")
    @PostMapping("/login")
    public Result<MediaSessionLoginVO> login(@Valid @RequestBody MediaSessionLoginRequest request) {
        return Result.success(authService.login(request));
    }

    @Operation(summary = "验证登录态", description = "用已保存的 Cookie 访问目标页面，判断登录是否仍然有效")
    @PostMapping("/verify")
    public Result<MediaSessionLoginVO> verify(@Valid @RequestBody MediaSessionVerifyRequest request) {
        return Result.success(authService.verify(request.getUrl()));
    }
}
