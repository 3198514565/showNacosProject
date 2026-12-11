package com.shownacos.novel.media.controller;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.Result;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.dto.ComicLabDownloadRequest;
import com.shownacos.novel.media.dto.ComicLabTargetRequest;
import com.shownacos.novel.media.dto.MediaUrlRequest;
import com.shownacos.novel.media.service.AuthorizedComicLabService;
import com.shownacos.novel.media.service.ComicLabLibraryService;
import com.shownacos.novel.media.service.ComicLabTargetService;
import com.shownacos.novel.media.vo.ComicLabBookVO;
import com.shownacos.novel.media.vo.ComicLabEmbedVO;
import com.shownacos.novel.media.vo.ComicLabLibraryPageVO;
import com.shownacos.novel.media.vo.ComicLabMoviePlayVO;
import com.shownacos.novel.media.vo.ComicLabMovieVO;
import com.shownacos.novel.media.vo.ComicLabTargetVO;
import com.shownacos.novel.media.vo.ComicLabWorkVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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

    @Operation(summary = "内嵌播放", description = "带验证墙或依赖登录态的视频站，返回可直接内嵌加载的官方播放页地址")
    @PostMapping("/embed")
    public Result<ComicLabEmbedVO> embed(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(comicLabService.buildEmbed(request.getUrl()));
    }

    @Operation(summary = "解析授权靶场视频", description = "返回完整版播放列表，绕过前端仅播放试看片段的限制")
    @PostMapping("/movie/parse")
    public Result<ComicLabMovieVO> parseMovie(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(comicLabService.parseMovie(request.getUrl()));
    }

    @Operation(summary = "准备在线播放", description = "视频未入库时先下载完整版，返回可直接播放的库内作品信息")
    @GetMapping("/movie/ensure")
    public Result<ComicLabMoviePlayVO> ensureMovie(@RequestParam("url") String url) {
        ComicLabMovieVO movie = comicLabService.parseMovie(url);
        boolean downloaded = false;
        if (comicLabLibraryService.findMovieFile(movie.getTargetId(), movie.getMovieId()) == null) {
            Path temp = null;
            try {
                temp = Files.createTempFile("movie-", ".ts");
                try (OutputStream out = Files.newOutputStream(temp)) {
                    comicLabService.downloadMovie(url, out);
                }
                comicLabLibraryService.saveMovie(movie, temp, comicLabService.fetchCover(movie));
                temp = null;
                downloaded = true;
            } catch (IOException e) {
                throw new BusinessException(ResultCode.SYSTEM_ERROR, "视频准备失败：" + e.getMessage());
            } finally {
                if (temp != null) {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException ignored) {
                        // 临时文件清理失败不影响响应
                    }
                }
            }
        }

        ComicLabMoviePlayVO play = new ComicLabMoviePlayVO();
        play.setTargetId(movie.getTargetId());
        play.setWorkId(movie.getMovieId());
        play.setTitle(movie.getTitle());
        play.setDownloaded(downloaded);
        log.info("视频已就绪可在线播放：视频地址={}，本次下载={}", url, downloaded);
        return Result.success(play);
    }

    @Operation(summary = "下载授权靶场视频", description = "下载完整版视频并写入漫画库，随后可从目录在线播放")
    @GetMapping("/movie/download")
    public void downloadMovie(@RequestParam("url") String url, HttpServletResponse response) {
        ComicLabMovieVO movie = comicLabService.parseMovie(url);
        Path temp = null;
        try {
            temp = Files.createTempFile("movie-", ".ts");
            try (OutputStream out = Files.newOutputStream(temp)) {
                comicLabService.downloadMovie(url, out);
            }
            Path stored = comicLabLibraryService.saveMovie(movie, temp, comicLabService.fetchCover(movie));
            temp = null;

            response.setContentType("video/mp2t");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"movie-" + movie.getMovieId() + ".ts\"");
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setContentLengthLong(Files.size(stored));
            Files.copy(stored, response.getOutputStream());
            response.getOutputStream().flush();
            log.info("授权靶场视频下载并入库完成：视频地址={}，分片={}", url, movie.getSegmentCount());
        } catch (IOException e) {
            // 浏览器中途取消下载属于正常操作，不再交给全局异常处理，避免向视频响应写入 JSON
            log.info("授权靶场视频下载中断：视频地址={}，原因={}", url, e.getMessage());
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响响应
                }
            }
        }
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

    /**
     * 读取库内媒体文件。
     * <p>
     * 图片直接整份返回；TS 视频必须支持 HTTP Range（206），否则浏览器只能顺序读完，
     * 播放器既不能拖动进度条，也无法先取文件尾部的索引信息。
     * 分片用 FileChannel 按需读取，避免把几百 MB 的视频整个读进内存。
     */
    @Operation(summary = "读取漫画媒体", description = "按清单顺序读取已下载图片或解密合并后的 TS 媒体，视频支持 Range 拖动")
    @GetMapping("/library/{targetId}/works/{workId}/chapters/{chapterId}/images/{filename:.+}")
    public void image(@PathVariable String targetId,
                      @PathVariable long workId,
                      @PathVariable long chapterId,
                      @PathVariable String filename,
                      @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
                      HttpServletResponse response) throws IOException {
        Path path = comicLabLibraryService.resolveImage(targetId, workId, chapterId, filename);
        long size = Files.size(path);

        // 直接写响应流，不经过 HttpMessageConverter：项目的 converter 列表不含
        // ResourceRegion/StreamingResponseBody，包在 ResponseEntity 里返回会被抛
        // HttpMessageNotWritableException，随后全局异常处理把 JSON 写进 206 响应，
        // 浏览器把这段 JSON 当视频解码，报 MEDIA_ELEMENT_ERROR: Format error。
        response.setContentType(contentTypeOf(filename).toString());
        response.setHeader(HttpHeaders.ACCEPT_RANGES, "bytes");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "public, max-age=86400");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + filename + "\"");
        response.setHeader(HttpHeaders.ETAG, "\"" + size + "-" + Files.getLastModifiedTime(path).toMillis() + "\"");

        List<HttpRange> ranges;
        try {
            ranges = HttpRange.parseRanges(rangeHeader == null ? "" : rangeHeader);
        } catch (IllegalArgumentException e) {
            // 语法不合法的 Range 直接按整份返回，兼容个别老播放器
            ranges = List.of();
        }

        if (ranges.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentLengthLong(size);
            Files.copy(path, response.getOutputStream());
            response.getOutputStream().flush();
            return;
        }

        // 只取第一段：播放器拖动时发的都是单段 Range，多段响应没有实际收益
        HttpRange range = ranges.get(0);
        long start = range.getRangeStart(size);
        long end = range.getRangeEnd(size);
        if (start >= size || start > end) {
            response.setStatus(HttpServletResponse.SC_REQUESTED_RANGE_NOT_SATISFIABLE);
            response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes */" + size);
            response.setContentLength(0);
            return;
        }

        long length = end - start + 1;
        response.setStatus(HttpServletResponse.SC_PARTIAL_CONTENT);
        response.setHeader(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + size);
        response.setContentLengthLong(length);
        writeRange(path, start, length, response.getOutputStream());
    }

    /** 用 FileChannel 定位后分块写出，避免把几百 MB 的视频整个读进内存。 */
    private void writeRange(Path path, long start, long length, OutputStream out) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            channel.position(start);
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            long remaining = length;
            while (remaining > 0) {
                buffer.clear();
                buffer.limit((int) Math.min(buffer.capacity(), remaining));
                int read = channel.read(buffer);
                if (read < 0) {
                    break;
                }
                out.write(buffer.array(), 0, read);
                remaining -= read;
            }
            out.flush();
        }
    }

    private MediaType contentTypeOf(String filename) {
        String name = filename.toLowerCase();
        if (name.endsWith(".txt")) {
            return MediaType.parseMediaType("text/plain;charset=UTF-8");
        }
        if (name.endsWith(".ts")) {
            return MediaType.parseMediaType("video/mp2t");
        }
        if (name.endsWith(".mp4")) {
            return MediaType.parseMediaType("video/mp4");
        }
        if (name.endsWith(".png")) {
            return MediaType.IMAGE_PNG;
        }
        if (name.endsWith(".gif")) {
            return MediaType.IMAGE_GIF;
        }
        if (name.endsWith(".webp")) {
            return MediaType.parseMediaType("image/webp");
        }
        return MediaType.IMAGE_JPEG;
    }
}

