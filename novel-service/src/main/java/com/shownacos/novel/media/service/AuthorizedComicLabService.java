package com.shownacos.novel.media.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.vo.ComicLabTargetVO;
import com.shownacos.novel.media.vo.ComicLabWorkVO;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 固定授权漫画靶场的专用审计逻辑。
 * 目标页面、API 和图片 CDN 均为精确域名白名单，不能作为其他站点的通用下载器使用。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthorizedComicLabService {

    private static final int MAX_CHAPTERS = 200;
    private static final int MAX_CATALOG_CHAPTERS = 1000;
    private static final int MAX_IMAGES_PER_CHAPTER = 1000;
    private static final int MAX_TOTAL_IMAGES = 20000;
    private static final int MAX_API_BYTES = 10 * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;
    private static final int DOWNLOAD_RETRIES = 3;

    private static final byte[] TYPE3_MARKER = {
            (byte) 0x88, (byte) 0xa8, 0x30, (byte) 0xcb, 0x10, 0x76
    };
    private static final byte[] TYPE3_KEY = "2019ysapp7527".getBytes(StandardCharsets.US_ASCII);

    private final NovelCrawlerService crawler;
    private final HlsComicMediaService hlsComicMediaService;
    private final ComicLabTargetService comicLabTargetService;
    private final ComicLabLibraryService comicLabLibraryService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${novel.crawl.concurrency:4}")
    private int concurrency;

    public ComicLabWorkVO parse(String rawUrl) {
        return loadCatalog(parsePage(rawUrl));
    }

    /**
     * 重新读取目录并核对每个章节 ID，避免把接口变成任意章节 ID 的下载入口。
     */
    public DownloadArchive createArchive(String rawUrl, List<Long> chapterIds) {
        ParsedPage page = parsePage(rawUrl);
        Set<Long> selectedIds = new LinkedHashSet<>();
        if (chapterIds != null) {
            chapterIds.stream().filter(id -> id != null && id > 0).forEach(selectedIds::add);
        }
        if (selectedIds.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请至少选择一个有效章节");
        }
        if (selectedIds.size() > MAX_CHAPTERS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "单次最多下载 " + MAX_CHAPTERS + " 个章节");
        }

        ComicLabWorkVO catalog = loadCatalog(page);
        Map<Long, ComicLabWorkVO.Chapter> available = new LinkedHashMap<>();
        catalog.getChapters().forEach(chapter -> available.put(chapter.getId(), chapter));

        for (Long chapterId : selectedIds) {
            if (!available.containsKey(chapterId)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "章节 " + chapterId + " 不属于当前作品，请重新解析目录");
            }
        }

        List<ChapterContent> selected = new ArrayList<>();
        int totalImages = 0;
        for (ComicLabWorkVO.Chapter chapter : catalog.getChapters()) {
            if (!selectedIds.contains(chapter.getId())) {
                continue;
            }
            ChapterContent content = loadChapter(page, chapter);
            totalImages += content.imageUrls().size();
            if (totalImages > MAX_TOTAL_IMAGES) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "所选章节超过单次 " + MAX_TOTAL_IMAGES + " 张图片的限制，请分批下载");
            }
            selected.add(content);
        }

        Path temp;
        try {
            temp = Files.createTempFile("authorized-comic-", ".zip");
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "无法创建临时下载文件：" + e.getMessage());
        }

        try {
            buildZip(selected, page, temp);
            comicLabLibraryService.saveDownload(catalog, temp);
            String archiveName;
            if (selected.size() == 1) {
                archiveName = "authorized-comic-" + page.workId() + "-" + selected.get(0).id() + ".zip";
            } else {
                archiveName = "authorized-comic-" + page.workId() + "-"
                        + selected.get(0).id() + "-" + selected.get(selected.size() - 1).id() + ".zip";
            }
            return new DownloadArchive(temp, archiveName, totalImages);
        } catch (BusinessException e) {
            deleteTemp(temp);
            throw e;
        } catch (IOException e) {
            deleteTemp(temp);
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "ZIP 文件生成失败：" + e.getMessage());
        }
    }

    private ComicLabWorkVO loadCatalog(ParsedPage page) {
        JsonNode root = fetchApi("/datav2/1/" + page.workId() + "/hjm.ojbk", page);
        JsonNode data = root.path("data");
        JsonNode chapterNodes = data.path("zhangjie");
        if (!chapterNodes.isArray()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "靶场目录接口未返回章节数组");
        }
        if (chapterNodes.size() > MAX_CATALOG_CHAPTERS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "作品章节过多，已停止解析");
        }

        ComicLabWorkVO work = new ComicLabWorkVO();
        work.setTargetId(page.target().getId());
        work.setWorkId(page.workId());
        work.setPageUrl(page.url());
        work.setTitle(data.path("manhua").path("title").asText("作品 " + page.workId()));
        int vipCount = 0;
        for (JsonNode node : chapterNodes) {
            long id = node.path("id").asLong(0);
            if (id <= 0) {
                continue;
            }
            ComicLabWorkVO.Chapter chapter = new ComicLabWorkVO.Chapter();
            chapter.setId(id);
            chapter.setTitle(node.path("name").asText("章节 " + id));
            chapter.setSort(node.path("sort").asInt(0));
            chapter.setType(node.path("type").asInt(0));
            chapter.setPrice(node.path("price").asInt(0));
            chapter.setVip(chapter.getType() == 1);
            if (chapter.getVip()) {
                vipCount++;
            }
            work.getChapters().add(chapter);
        }
        if (work.getChapters().isEmpty()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "当前作品没有可下载章节");
        }
        work.setChapterCount(work.getChapters().size());
        work.setVipCount(vipCount);
        return work;
    }

    private ChapterContent loadChapter(ParsedPage page, ComicLabWorkVO.Chapter chapter) {
        JsonNode root = fetchApi("/data/zjv2/" + chapter.getId() + "/hjm.ojbk", page);
        JsonNode data = root.path("data");
        String rawImages = data.path("imgurl").asText("");
        Set<String> imageUrls = new LinkedHashSet<>();
        for (String item : rawImages.split(",")) {
            String url = item.trim();
            if (!url.isEmpty()) {
                imageUrls.add(requireAllowedUrl(url, page.target().getImageHosts()));
            }
        }
        if (imageUrls.isEmpty()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "章节「" + chapter.getTitle() + "」没有返回图片或媒体地址");
        }
        if (imageUrls.size() > MAX_IMAGES_PER_CHAPTER) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "章节「" + chapter.getTitle() + "」超过单章媒体地址数量限制");
        }

        int chapterType = data.path("type").asInt(chapter.getType());
        int imageType = data.path("imgtype").asInt(-1);
        if (chapterType != 2 && imageType != 1 && imageType != 3) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "章节「" + chapter.getTitle() + "」的图片类型 imgtype=" + imageType + " 尚未支持");
        }
        if (chapterType != 1 && chapterType != 2) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "章节「" + chapter.getTitle() + "」的内容类型 type=" + chapterType + " 尚未支持");
        }
        return new ChapterContent(chapter.getId(), chapter.getTitle(), chapterType,
                imageType, List.copyOf(imageUrls));
    }

    private JsonNode fetchApi(String path, ParsedPage page) {
        String apiHost = URI.create(page.target().getApiBase()).getHost();
        String url = requireAllowedUrl(page.target().getApiBase() + path, apiHost);
        NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(url, page.url());
        requireAllowedUrl(binary.getFinalUrl(), apiHost);
        if (binary.getContent() == null || binary.getContent().length == 0) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "靶场接口返回空响应");
        }
        if (binary.getContent().length > MAX_API_BYTES) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "靶场接口响应过大，已停止解析");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(binary.getContent());
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("响应不是 JSON 对象");
            }
            if (root.path("enc").asBoolean(false) && root.path("data").isTextual()) {
                String first = new String(Base64.getDecoder().decode(root.path("data").asText()),
                        StandardCharsets.UTF_8);
                String reversed = new StringBuilder(first).reverse().toString();
                byte[] decoded = Base64.getDecoder().decode(reversed);
                ((ObjectNode) root).set("data", objectMapper.readTree(decoded));
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "靶场接口响应解码失败：" + e.getMessage());
        }

        if (root.path("code").asInt(-1) != 200) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "靶场接口业务错误 " + root.path("code").asInt(-1) + "："
                            + root.path("msg").asText("未知错误"));
        }
        if (!root.has("data")) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "靶场接口缺少 data 数据");
        }
        return root;
    }

    private void buildZip(List<ChapterContent> chapters, ParsedPage page, Path target) throws IOException {
        int workers = Math.max(1, Math.min(concurrency, 6));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target), StandardCharsets.UTF_8)) {
            for (ChapterContent chapter : chapters) {
                if (chapter.chapterType() == 2) {
                    String entryName = "chapter-" + chapter.id() + "/001.ts";
                    hlsComicMediaService.writeTs(zip, pool, workers, entryName,
                            chapter.imageUrls(), page.url(), page.target().getImageHosts());
                } else {
                    writeChapter(zip, pool, workers, chapter, page);
                }
            }
            zip.finish();
        } finally {
            pool.shutdownNow();
        }
    }

    /** 有界并发下载，按原始图片索引依次写入 ZIP，同时限制乱序缓存的内存占用。 */
    private void writeChapter(ZipOutputStream zip, ExecutorService pool, int workers,
                              ChapterContent chapter, ParsedPage page) throws IOException {
        CompletionService<DecodedImage> completion = new ExecutorCompletionService<>(pool);
        Map<Integer, DecodedImage> ready = new LinkedHashMap<>();
        int submitted = 0;
        int completed = 0;
        int nextWriteIndex = 0;
        try {
            while (completed < chapter.imageUrls().size()) {
                while (submitted < chapter.imageUrls().size() && submitted - nextWriteIndex < workers) {
                    int imageIndex = submitted++;
                    String imageUrl = chapter.imageUrls().get(imageIndex);
                    completion.submit(() -> fetchImage(imageUrl, chapter.imageType(), page, imageIndex));
                }

                Future<DecodedImage> future = completion.take();
                try {
                    DecodedImage image = future.get();
                    ready.put(image.index(), image);
                    completed++;
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof BusinessException businessException) {
                        throw businessException;
                    }
                    throw new BusinessException(ResultCode.REMOTE_ERROR,
                            "章节「" + chapter.title() + "」图片下载失败：" + e.getCause().getMessage());
                }

                while (ready.containsKey(nextWriteIndex)) {
                    DecodedImage image = ready.remove(nextWriteIndex);
                    String entryName = String.format("chapter-%d/%03d%s",
                            chapter.id(), nextWriteIndex + 1, image.extension());
                    zip.putNextEntry(new ZipEntry(entryName));
                    zip.write(image.bytes());
                    zip.closeEntry();
                    nextWriteIndex++;
                }
            }
            log.info("授权靶场章节下载完成：chapterId={}，图片={}", chapter.id(), completed);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("章节下载已中断", e);
        }
    }

    private DecodedImage fetchImage(String imageUrl, int imageType, ParsedPage page, int index) {
        BusinessException lastError = null;
        for (int attempt = 1; attempt <= DOWNLOAD_RETRIES; attempt++) {
            try {
                NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(imageUrl, page.url());
                requireAllowedUrl(binary.getFinalUrl(), page.target().getImageHosts());
                byte[] encrypted = binary.getContent();
                if (encrypted == null || encrypted.length < 100) {
                    throw new BusinessException(ResultCode.REMOTE_ERROR, "图片内容为空或过小");
                }
                if (encrypted.length > MAX_IMAGE_BYTES) {
                    throw new BusinessException(ResultCode.REMOTE_ERROR, "单张图片超过大小限制");
                }
                byte[] bytes = decodeImage(encrypted, imageType);
                return new DecodedImage(index, bytes, detectImageExtension(bytes));
            } catch (BusinessException e) {
                lastError = e;
                if (attempt < DOWNLOAD_RETRIES) {
                    try {
                        Thread.sleep(300L * attempt);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new BusinessException(ResultCode.REMOTE_ERROR, "图片下载已中断");
                    }
                }
            }
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR,
                "第 " + (index + 1) + " 张图片重试后仍失败："
                        + (lastError == null ? "未知错误" : lastError.getMessage()));
    }

    /** 与靶场前端 image-load.js 的 imgtype=3 分支保持一致。 */
    private byte[] decodeImage(byte[] input, int imageType) {
        if (imageType == 1) {
            return input;
        }
        byte[] bytes = input.clone();
        boolean markerMatched = false;
        for (int i = 0; i < TYPE3_MARKER.length && i < bytes.length; i++) {
            if (bytes[i] == TYPE3_MARKER[i]) {
                markerMatched = true;
                break;
            }
        }
        if (markerMatched) {
            for (int i = 0; i < bytes.length; i++) {
                bytes[i] = i < TYPE3_MARKER.length && bytes[i] == TYPE3_MARKER[i]
                        ? 0
                        : (byte) (bytes[i] ^ 0xa3);
            }
        } else if (!hasImageSignature(bytes)) {
            int limit = Math.min(100, bytes.length);
            for (int i = 0; i < limit; i++) {
                bytes[i] ^= TYPE3_KEY[i % TYPE3_KEY.length];
            }
        }
        return bytes;
    }

    private String detectImageExtension(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xff
                && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return ".jpg";
        }
        if (bytes.length >= 8 && (bytes[0] & 0xff) == 0x89
                && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47
                && bytes[4] == 0x0d && bytes[5] == 0x0a && bytes[6] == 0x1a && bytes[7] == 0x0a) {
            return ".png";
        }
        if (bytes.length >= 6) {
            String gif = new String(bytes, 0, 6, StandardCharsets.US_ASCII);
            if ("GIF87a".equals(gif) || "GIF89a".equals(gif)) {
                return ".gif";
            }
        }
        if (bytes.length >= 12 && "RIFF".equals(new String(bytes, 0, 4, StandardCharsets.US_ASCII))
                && "WEBP".equals(new String(bytes, 8, 4, StandardCharsets.US_ASCII))) {
            return ".webp";
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR, "解码结果不是有效的 JPEG/PNG/GIF/WEBP 图片");
    }

    private boolean hasImageSignature(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xff) == 0xff
                && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff) {
            return true;
        }
        if (bytes.length >= 4 && (bytes[0] & 0xff) == 0x89
                && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47) {
            return true;
        }
        return bytes.length >= 3 && bytes[0] == 0x47 && bytes[1] == 0x49 && bytes[2] == 0x46;
    }

    private ParsedPage parsePage(String rawUrl) {
        URI uri = parseExternalUri(rawUrl);
        ComicLabTargetVO target = comicLabTargetService.match(uri);
        if (target == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "该地址不在授权靶场白名单中，请先在「靶场设置」里添加作品示例地址");
        }

        String idValue = null;
        String query = uri.getRawQuery();
        if (query != null) {
            for (String pair : query.split("&")) {
                int separator = pair.indexOf('=');
                String key = decodeQuery(separator >= 0 ? pair.substring(0, separator) : pair);
                if ("id".equals(key)) {
                    if (idValue != null) {
                        throw new BusinessException(ResultCode.PARAM_ERROR, "作品地址包含重复 id 参数");
                    }
                    idValue = decodeQuery(separator >= 0 ? pair.substring(separator + 1) : "");
                }
            }
        }
        if (idValue == null || !idValue.matches("\\d{1,9}")) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "作品地址缺少有效数字 id 参数");
        }
        return new ParsedPage(Long.parseLong(idValue), uri.toString(), target);
    }

    private String requireAllowedUrl(String rawUrl, String expectedHost) {
        return parseAllowedUri(rawUrl, expectedHost).toString();
    }

    private String requireAllowedUrl(String rawUrl, List<String> expectedHosts) {
        URI uri = parseExternalUri(rawUrl);
        boolean allowed = expectedHosts != null && expectedHosts.stream()
                .anyMatch(host -> host.equalsIgnoreCase(uri.getHost()));
        if (!allowed) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "图片地址超出当前靶场授权 CDN 范围：" + uri.getHost());
        }
        return uri.toString();
    }

    private URI parseAllowedUri(String rawUrl, String expectedHost) {
        URI uri = parseExternalUri(rawUrl);
        if (!expectedHost.equalsIgnoreCase(uri.getHost())) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "目标超出授权范围，仅允许 HTTPS 域名：" + expectedHost);
        }
        return uri;
    }

    private URI parseExternalUri(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "地址不能为空");
        }
        try {
            URI uri = URI.create(crawler.validateAndNormalize(rawUrl.trim()));
            boolean validPort = uri.getPort() == -1 || uri.getPort() == 443;
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !validPort || uri.getUserInfo() != null) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "仅允许无用户信息的 HTTPS 地址");
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "地址格式无效：" + e.getMessage());
        }
    }

    private String decodeQuery(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "作品地址查询参数编码无效");
        }
    }

    private void deleteTemp(Path temp) {
        try {
            Files.deleteIfExists(temp);
        } catch (IOException e) {
            log.warn("清理靶场临时 ZIP 失败：{}，原因：{}", temp, e.getMessage());
        }
    }

    private record ParsedPage(long workId, String url, ComicLabTargetVO target) {
    }

    private record ChapterContent(long id, String title, int chapterType, int imageType, List<String> imageUrls) {
    }

    private record DecodedImage(int index, byte[] bytes, String extension) {
    }

    public record DownloadArchive(Path path, String filename, int imageCount) {
    }
}
