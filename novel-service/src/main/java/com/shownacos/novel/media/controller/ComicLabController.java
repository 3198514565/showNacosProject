package com.shownacos.novel.media.controller;

import com.shownacos.common.result.Result;
import com.shownacos.novel.media.dto.ComicLabDownloadRequest;
import com.shownacos.novel.media.dto.ComicLabTargetRequest;
import com.shownacos.novel.media.dto.MediaUrlRequest;
import com.shownacos.novel.media.service.AuthorizedComicLabService;
import com.shownacos.novel.media.service.ComicLabLibraryService;
import com.shownacos.novel.media.service.ComicLabTargetService;
import com.shownacos.novel.media.vo.ComicLabBookVO;
import com.shownacos.novel.media.vo.ComicLabLibraryPageVO;
import com.shownacos.novel.media.vo.ComicLabTargetVO;
import com.shownacos.novel.media.vo.ComicLabWorkVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 仅限已登记授权靶场的漫画解析与下载，其他站点一律拒绝。
 */
@Slf4j
@Tag(name = "授权漫画靶场")
@RestController
@RequestMapping("/api/media/lab/comic")
@RequiredArgsConstructor
public class ComicLabController {

    private final AuthorizedComicLabService comicLabService;
    private final ComicLabLibraryService comicLabLibraryService;
    private final ComicLabTargetService comicLabTargetService;

    @Operation(summary = "授权靶场列表", description = "返回内置与自定义的授权靶场白名单")
    @GetMapping("/targets")
    public Result<List<ComicLabTargetVO>> targets() {
        return Result.success(comicLabTargetService.list());
    }

    @Operation(summary = "添加授权靶场", description = "登记作品示例地址及同结构 API、图片 CDN 白名单")
    @PostMapping("/targets")
    public Result<ComicLabTargetVO> addTarget(@Valid @RequestBody ComicLabTargetRequest request) {
        return Result.success(comicLabTargetService.add(request));
    }

    @Operation(summary = "删除自定义靶场", description = "只删除自定义配置，不删除已经下载的漫画")
    @DeleteMapping("/targets/{targetId}")
    public Result<Void> deleteTarget(@PathVariable String targetId) {
        comicLabTargetService.delete(targetId);
        return Result.success(null);
    }

    @Operation(summary = "解析授权靶场作品", description = "匹配已登记靶场详情页地址，返回作品与章节列表")
    @PostMapping("/parse")
    public Result<ComicLabWorkVO> parse(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(comicLabService.parse(request.getUrl()));
    }

    @Operation(summary = "下载所选章节", description = "重新核对作品目录，解码所选章节图片并打包为 ZIP")
    @PostMapping("/download")
    public void download(@Valid @RequestBody ComicLabDownloadRequest request,
                         HttpServletResponse response) throws IOException {
        AuthorizedComicLabService.DownloadArchive archive = comicLabService.createArchive(
                request.getUrl(), request.getChapterIds());
        try {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + archive.filename() + "\"");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setContentLengthLong(Files.size(archive.path()));
            Files.copy(archive.path(), response.getOutputStream());
            response.getOutputStream().flush();
            log.info("授权靶场章节打包完成：作品地址={}，图片={}，文件={}",
                    request.getUrl(), archive.imageCount(), archive.filename());
        } finally {
            Files.deleteIfExists(archive.path());
        }
    }

    @Operation(summary = "已下载漫画目录", description = "按作品分组并分页返回，每页默认 6 本")
    @GetMapping("/library")
    public Result<ComicLabLibraryPageVO> library(@RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "6") int size) {
        return Result.success(comicLabLibraryService.list(page, size));
    }

    @Operation(summary = "漫画阅读目录", description = "返回一本漫画已下载的章节与有序图片文件名")
    @GetMapping("/library/{targetId}/works/{workId}")
    public Result<ComicLabBookVO> book(@PathVariable String targetId, @PathVariable long workId) {
        return Result.success(comicLabLibraryService.getBook(targetId, workId));
    }

    @Operation(summary = "读取漫画媒体", description = "按清单顺序读取已下载图片或解密合并后的 TS 媒体")
    @GetMapping("/library/{targetId}/works/{workId}/chapters/{chapterId}/images/{filename:.+}")
    public ResponseEntity<Resource> image(@PathVariable String targetId,
                                          @PathVariable long workId,
                                          @PathVariable long chapterId,
                                          @PathVariable String filename) throws IOException {
        Path path = comicLabLibraryService.resolveImage(targetId, workId, chapterId, filename);
        MediaType contentType = filename.endsWith(".ts")
                ? MediaType.parseMediaType("video/mp2t")
                : MediaType.IMAGE_JPEG;
        if (filename.endsWith(".png")) {
            contentType = MediaType.IMAGE_PNG;
        } else if (filename.endsWith(".gif")) {
            contentType = MediaType.IMAGE_GIF;
        } else if (filename.endsWith(".webp")) {
            contentType = MediaType.parseMediaType("image/webp");
        }
        return ResponseEntity.ok()
                .contentType(contentType)
                .contentLength(Files.size(path))
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=86400")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + filename + "\"")
                .body(new FileSystemResource(path));
    }
}
