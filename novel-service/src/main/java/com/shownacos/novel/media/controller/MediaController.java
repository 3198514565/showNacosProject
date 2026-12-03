package com.shownacos.novel.media.controller;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.Result;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.generate.prompt.ImagePromptVO;
import com.shownacos.novel.generate.prompt.LlmImageToPromptServiceImpl;
import com.shownacos.novel.generate.prompt.LocalFallbackImageToPromptServiceImpl;
import com.shownacos.novel.generate.prompt.VisionProperties;
import com.shownacos.novel.generate.service.ComfyUIClient;
import com.shownacos.novel.media.dto.GalleryDownloadRequest;
import com.shownacos.novel.media.dto.GalleryUrlsRequest;
import com.shownacos.novel.media.dto.MediaAlternativesRequest;
import com.shownacos.novel.media.dto.MediaLibrarySaveRequest;
import com.shownacos.novel.media.dto.MediaUrlRequest;
import com.shownacos.novel.media.service.MediaCrawlerService;
import com.shownacos.novel.media.service.MediaDownloadService;
import com.shownacos.novel.media.service.MediaLibraryService;
import com.shownacos.novel.media.service.MediaProxyService;
import com.shownacos.novel.media.service.MediaSourceService;
import com.shownacos.novel.media.vo.ComicDetailVO;
import com.shownacos.novel.media.vo.GalleryPreviewVO;
import com.shownacos.novel.media.vo.GalleryTocVO;
import com.shownacos.novel.media.vo.MediaAlternativesVO;
import com.shownacos.novel.media.vo.MediaLibraryItemVO;
import com.shownacos.novel.media.vo.VideoPreviewVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

@Slf4j
@Tag(name = "娱乐媒体")
@RestController
@RequestMapping("/api/media")
@RequiredArgsConstructor
public class MediaController {

    private final MediaCrawlerService mediaCrawlerService;
    private final MediaDownloadService mediaDownloadService;
    private final MediaProxyService mediaProxyService;
    private final MediaLibraryService mediaLibraryService;
    private final MediaSourceService mediaSourceService;
    private final LlmImageToPromptServiceImpl llmImageToPromptService;
    private final LocalFallbackImageToPromptServiceImpl localImageToPromptService;
    private final VisionProperties visionProperties;
    private final ComfyUIClient comfyUIClient;

    @Operation(summary = "提取图片提示词", description = "优先调用视觉大模型，未配置 Key 或调用失败时自动降级为本地规则解析")
    @PostMapping(value = "/prompt/extract", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<ImagePromptVO> extractImagePrompt(@RequestParam("file") MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请先选择图片");
        }
        ImagePromptVO result = new ImagePromptVO();
        if (visionProperties.isConfigured()) {
            try {
                result.setPrompt(llmImageToPromptService.extractPrompt(file));
                result.setSource("llm");
                return Result.success(result);
            } catch (Exception e) {
                log.warn("视觉大模型解析失败，降级为本地解析：{}", e.getMessage());
                result.setMessage("大模型解析失败，已使用本地兜底：" + e.getMessage());
            }
        } else {
            result.setMessage("未配置 ai.vision.api-key，已使用本地兜底解析");
        }
        result.setPrompt(localImageToPromptService.extractPrompt(file));
        result.setSource("local");
        return Result.success(result);
    }

    @Operation(summary = "上传参考图（供图生图 / 图生视频使用）")
    @PostMapping(value = "/upload-reference", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<String> uploadReference(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "参考图为空，请重新选择");
        }
        String original = file.getOriginalFilename();
        String ext = ".png";
        if (original != null) {
            int dot = original.lastIndexOf('.');
            if (dot >= 0 && original.length() - dot <= 8) {
                ext = original.substring(dot).toLowerCase(java.util.Locale.ROOT);
            }
        }
        String filename = "shownacos-ref-" + System.currentTimeMillis() + ext;
        try {
            // 交给 ComfyUI 自己的 /upload/image 接口落盘。
            // 以前把文件写死到 D:\ComfyUI\input\，一旦和 ComfyUI 实际目录不一致，
            // LoadImage 就会报 invalid image file（文件其实没进 ComfyUI 的 input 目录）。
            return Result.success(comfyUIClient.uploadImage(filename, file.getBytes()));
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "读取上传文件失败：" + e.getMessage());
        }
    }

    @Operation(summary = "解析图集", description = "提取漫画 / 图片页的图片与下一页地址，用于在线阅读")
    @PostMapping("/gallery/preview")
    public Result<GalleryPreviewVO> galleryPreview(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(mediaCrawlerService.parseGallery(request.getUrl()));
    }

    @Operation(summary = "解析图集目录", description = "解析漫画 / 图片站点目录页，一次返回多个作品或章节条目")
    @PostMapping("/gallery/toc")
    public Result<GalleryTocVO> galleryToc(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(mediaCrawlerService.parseGalleryToc(request.getUrl()));
    }


    @Operation(summary = "获取所有分类")
    @GetMapping("/categories")
    public Result<java.util.Set<String>> getAllCategories() {
        java.util.Set<String> categories = new java.util.HashSet<>();
        // 扫描 image 和 video 目录
        for (String kind : new String[]{"image", "video"}) {
            try {
                java.nio.file.Path dir = java.nio.file.Paths.get(System.getProperty("user.home", "."), "show-nacos-media", kind);
                if (java.nio.file.Files.exists(dir)) {
                    java.nio.file.Files.list(dir).forEach(path -> {
                        String name = path.getFileName().toString();
                        if (!name.endsWith(".txt")) {
                            int idx = name.indexOf('_');
                            if (idx > 0 && name.substring(idx + 1).startsWith("gen-")) {
                                categories.add(name.substring(0, idx));
                            }
                        }
                    });
                }
            } catch (Exception ignored) {}
        }
        return Result.success(categories);
    }

    @Operation(summary = "批量修改媒体分类")
    @PostMapping("/library/change-category")
    public Result<Void> changeCategory(@RequestBody java.util.Map<String, Object> body) {
        String category = (String) body.get("category");
        java.util.List<java.util.Map<String, String>> files = (java.util.List) body.get("files");

        if (files != null) {
            for (java.util.Map<String, String> file : files) {
                String kind = file.get("kind");
                String name = file.get("name");
                if (kind != null && name != null) {
                    mediaLibraryService.renameCategory(kind, name, category);
                }
            }
        }
        return Result.success(null);
    }
    @Operation(summary = "打包下载图集", description = "按下一页连续抓取图片并打包为 ZIP")
    @PostMapping("/gallery/download")
    public void galleryDownload(@Valid @RequestBody GalleryDownloadRequest request, HttpServletResponse response)
            throws IOException {
        GalleryPreviewVO firstPage = mediaCrawlerService.parseGallery(request.getUrl());
        String filename = safeFilename(firstPage.getTitle()) + ".zip";
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, attachmentHeader(filename));
        MediaDownloadService.ZipSummary summary;
        try {
            summary = mediaDownloadService.writeZip(firstPage, request.getMaxPages(), response.getOutputStream());
        } catch (RuntimeException e) {
            // 打包失败时还没写出内容，重置响应让全局异常处理返回 JSON 提示
            response.reset();
            throw e;
        }
        log.info("图集打包完成：{}，页数={}，图片={}，失败={}",
                firstPage.getPageUrl(), summary.pages(), summary.images(), summary.failed());
    }

    @Operation(summary = "解析多图直链", description = "把粘贴的多张图片地址直接组装成预览结果，适用于反爬或纯 JS 页面")
    @PostMapping("/gallery/urls")
    public Result<GalleryPreviewVO> galleryUrls(@Valid @RequestBody GalleryUrlsRequest request) {
        return Result.success(mediaCrawlerService.previewFromUrls(request.getUrls()));
    }

    @Operation(summary = "打包下载多图直链", description = "按图片直链并发下载并打包为 ZIP")
    @PostMapping("/gallery/download-urls")
    public void galleryDownloadUrls(@Valid @RequestBody GalleryUrlsRequest request, HttpServletResponse response)
            throws IOException {
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, attachmentHeader("images.zip"));
        MediaDownloadService.ZipSummary summary;
        try {
            summary = mediaDownloadService.writeZipFromUrls(request.getUrls(), response.getOutputStream());
        } catch (RuntimeException e) {
            // 打包失败时还没写出内容，重置响应让全局异常处理返回 JSON 提示
            response.reset();
            throw e;
        }
        log.info("直链打包完成：图片={}，失败={}", summary.images(), summary.failed());
    }

    @Operation(summary = "已下载媒体列表", description = "列出媒体库中已下载的图片 / 视频，供页面回看")
    @GetMapping("/library")
    public Result<List<MediaLibraryItemVO>> library(@RequestParam(defaultValue = "image") String kind) {
        return Result.success(mediaLibraryService.list(kind));
    }

    @Operation(summary = "保存到媒体库", description = "由后端抓取资源并落盘，返回库内条目")
    @PostMapping("/library/save")
    public Result<MediaLibraryItemVO> saveToLibrary(@Valid @RequestBody MediaLibrarySaveRequest request) {
        return Result.success(mediaLibraryService.saveFromUrl(
                request.getUrl(), request.getReferer(), request.getKind()));
    }

    @Operation(summary = "上传文件到媒体库", description = "本地选择的图片 / 视频入库，下载后可在页面回看")
    @PostMapping(value = "/library/upload", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<MediaLibraryItemVO> uploadToLibrary(@RequestParam("file") MultipartFile file,
                                                      @RequestParam(defaultValue = "image") String kind)
            throws IOException {
        return Result.success(mediaLibraryService.saveUpload(kind, file.getOriginalFilename(), file.getBytes()));
    }

    @Operation(summary = "读取媒体库文件", description = "按文件名返回图片 / 视频，支持浏览器内联预览与下载")
    @GetMapping("/library/file")
    public ResponseEntity<Resource> libraryFile(@RequestParam String kind,
                                                @RequestParam String name,
                                                @RequestParam(defaultValue = "false") boolean download) {
        Path path = mediaLibraryService.resolve(kind, name);
        String contentType = mediaLibraryService.contentTypeOf(name);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .header(HttpHeaders.CACHE_CONTROL, "public, max-age=600");
        if (download) {
            builder.header(HttpHeaders.CONTENT_DISPOSITION, attachmentHeader(name));
        }
        return builder.body(new FileSystemResource(path));
    }

    @Operation(summary = "删除媒体库文件")
    @DeleteMapping("/library/file")
    public Result<Void> deleteLibraryFile(@RequestParam String kind, @RequestParam String name) {
        mediaLibraryService.delete(kind, name);
        return Result.success(null);
    }

    @Operation(summary = "解析漫画章节", description = "解析漫画作品详情页，返回封面与章节列表")
    @PostMapping("/comic/chapters")
    public Result<ComicDetailVO> comicChapters(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(mediaCrawlerService.parseComicChapters(request.getUrl()));
    }

    @Operation(summary = "换源检索", description = "原站点是登录 / 会员付费墙时，用作品名在其他公开站点找同一部作品")
    @PostMapping("/alternatives")
    public Result<MediaAlternativesVO> alternatives(@Valid @RequestBody MediaAlternativesRequest request) {
        return Result.success(mediaSourceService.findAlternatives(request));
    }

    @Operation(summary = "解析视频目录", description = "解析视频站点列表页，一次返回多个视频条目")
    @PostMapping("/video/toc")
    public Result<GalleryTocVO> videoToc(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(mediaCrawlerService.parseGalleryToc(request.getUrl()));
    }

    @Operation(summary = "解析视频", description = "提取 mp4 / webm 直链与嵌入播放器地址，用于在线预览")
    @PostMapping("/video/preview")
    public Result<VideoPreviewVO> videoPreview(@Valid @RequestBody MediaUrlRequest request) {
        return Result.success(mediaCrawlerService.parseVideo(request.getUrl()));
    }

    @Operation(summary = "媒体代理", description = "流式转发远程图片 / 视频，规避防盗链并支持 Range 拖动")
    @GetMapping("/proxy")
    public ResponseEntity<StreamingResponseBody> proxy(@RequestParam("url") String url,
                                                       @RequestParam(required = false) String referer,
                                                       @RequestParam(defaultValue = "false") boolean download,
                                                       @RequestHeader(value = "Range", required = false) String range) {
        MediaProxyService.ProxyResponse remote = mediaProxyService.open(url, referer, range);

        HttpHeaders headers = new HttpHeaders();
        String contentType = remote.contentType();
        headers.set(HttpHeaders.CONTENT_TYPE, contentType);
        if (remote.contentLength() >= 0) {
            headers.setContentLength(remote.contentLength());
        }
        if (remote.contentRange() != null) {
            headers.set("Content-Range", remote.contentRange());
        }
        headers.set(HttpHeaders.ACCEPT_RANGES, remote.acceptRanges());
        headers.set(HttpHeaders.CACHE_CONTROL, "public, max-age=3600");
        if (download) {
            headers.set(HttpHeaders.CONTENT_DISPOSITION,
                    attachmentHeader(filenameOf(remote.finalUrl(), contentType)));
        } else {
            headers.set(HttpHeaders.CONTENT_DISPOSITION,
                    "inline; filename*=UTF-8''" + encodeFilename(filenameOf(remote.finalUrl(), contentType)));
        }

        StreamingResponseBody body = outputStream -> {
            try (InputStream input = remote.body()) {
                input.transferTo(outputStream);
            }
        };
        return new ResponseEntity<>(body, headers, HttpStatus.valueOf(remote.status()));
    }

    private String attachmentHeader(String filename) {
        return "attachment; filename=\"" + asciiFallback(filename) + "\"; filename*=UTF-8''"
                + encodeFilename(filename);
    }

    private String encodeFilename(String filename) {
        return URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String asciiFallback(String filename) {
        String ascii = filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return ascii.isBlank() ? "download" : ascii;
    }

    private String safeFilename(String title) {
        String value = title == null ? "" : title.trim();
        if (value.isEmpty()) {
            return "gallery";
        }
        return value.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    private String filenameOf(String url, String contentType) {
        String path = "/";
        try {
            path = URI.create(url).getPath();
        } catch (IllegalArgumentException e) {
            // 忽略无法解析的地址，退回通用文件名
        }
        String name = path == null || path.isBlank() ? "media" : path.substring(path.lastIndexOf('/') + 1);
        try {
            name = URLDecoder.decode(name, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // 保留原始文件名
        }
        if (name.isBlank()) {
            name = "media";
        }
        if (!name.contains(".")) {
            name = name + extensionOf(contentType);
        }
        return safeFilename(name);
    }

    private String extensionOf(String contentType) {
        String type = contentType == null ? "" : contentType.toLowerCase();
        if (type.contains("video/mp4")) {
            return ".mp4";
        }
        if (type.contains("video/webm")) {
            return ".webm";
        }
        if (type.contains("image/jpeg")) {
            return ".jpg";
        }
        if (type.contains("image/png")) {
            return ".png";
        }
        if (type.contains("image/gif")) {
            return ".gif";
        }
        if (type.contains("image/webp")) {
            return ".webp";
        }
        return "";
    }
}
