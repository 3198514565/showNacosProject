package com.shownacos.novel.media.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.vo.ComicLabEmbedVO;
import com.shownacos.novel.media.vo.ComicLabListingItemVO;
import com.shownacos.novel.media.vo.ComicLabMovieVO;
import com.shownacos.novel.media.vo.ComicLabTargetVO;
import com.shownacos.novel.media.vo.ComicLabWorkVO;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.Charset;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
    /** 长条漫单章可达数千张，上限放宽到 10000，仅用于拦截明显异常的数据 */
    private static final int MAX_IMAGES_PER_CHAPTER = 10000;
    /** 与单章上限配套放宽，避免多章长条漫刚放开单章又撞单次总量限制 */
    private static final int MAX_TOTAL_IMAGES = 100000;
    /** 小说纯文本章节的章节类型，与漫画(1)、有声漫/视频(2) 区分 */
    private static final int TEXT_CHAPTER = 3;
    private static final Pattern IMG_TAG =
            Pattern.compile("<img[^>]+src=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern IPV4_LITERAL = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final int MAX_API_BYTES = 10 * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;
    private static final int DOWNLOAD_RETRIES = 3;

    private static final byte[] TYPE3_MARKER = {
            (byte) 0x88, (byte) 0xa8, 0x30, (byte) 0xcb, 0x10, 0x76
    };
    private static final byte[] TYPE3_KEY = "2019ysapp7527".getBytes(StandardCharsets.US_ASCII);

    private static final int MAX_LISTING_WORKS = 300;
    /** 列表页未携带有效分类 id 时使用的推荐分类 */
    private static final String DEFAULT_LISTING_CATEGORY = "58";
    private static final List<String> LISTING_FALLBACK_CATEGORIES =
            List.of(DEFAULT_LISTING_CATEGORY, "59", "60");

    private final NovelCrawlerService crawler;
    private final HlsComicMediaService hlsComicMediaService;
    private final ComicLabTargetService comicLabTargetService;
    private final ComicLabLibraryService comicLabLibraryService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${novel.crawl.concurrency:4}")
    private int concurrency;

    public ComicLabWorkVO parse(String rawUrl) {
        ParsedPage page = parsePage(rawUrl);
        if (page.workId() <= 0) {
            return loadListing(page);
        }
        if (page.kind() == PageKind.UNKNOWN) {
            page = resolveUnknownKind(page);
        }
        if (page.kind() == PageKind.BOOK) {
            return loadBookCatalog(page);
        }
        return loadCatalog(page);
    }

    /**
     * 内嵌播放：这类站点有 JS 验证墙、播放地址又依赖登录态，服务端拿不到可播放的流地址，
     * 只能让浏览器带着本地会话直接加载官方播放页。这里只做协议与主机校验，不限端口、不查靶场白名单。
     */
    public ComicLabEmbedVO buildEmbed(String rawUrl) {
        String value = rawUrl == null ? "" : rawUrl.trim();
        if (value.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请输入要内嵌播放的页面地址");
        }
        if (!value.matches("(?i)^https?://.*")) {
            value = "https://" + value;
        }

        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "页面地址格式不正确");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "内嵌播放只支持 http/https 地址");
        }
        String authority = uri.getRawAuthority();
        if (authority == null || authority.isBlank() || authority.contains("@")) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "页面地址缺少有效的主机名");
        }
        String host = uri.getHost() == null ? authority.replaceFirst(":\\d+$", "") : uri.getHost();
        if (isLocalHost(host)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "内嵌播放不支持本机或内网地址");
        }

        StringBuilder normalized = new StringBuilder(scheme.toLowerCase()).append("://").append(authority);
        normalized.append(uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath());
        if (uri.getRawQuery() != null) {
            normalized.append('?').append(uri.getRawQuery());
        }
        if (uri.getRawFragment() != null) {
            normalized.append('#').append(uri.getRawFragment());
        }

        ComicLabEmbedVO vo = new ComicLabEmbedVO();
        vo.setPageUrl(normalized.toString());
        vo.setEmbedUrl(normalized.toString());
        vo.setHost(host.toLowerCase());
        try {
            // 新域名自动保存，下次可直接在「靶场设置」里复用
            comicLabTargetService.autoRegister(normalized.toString());
        } catch (BusinessException e) {
            log.debug("内嵌播放域名自动登记失败：{}", e.getMessage());
        }
        return vo;
    }

    /** 拒绝本机与内网地址，避免把内嵌播放当成探测本地服务的入口。 */
    private boolean isLocalHost(String host) {
        String value = host.toLowerCase();
        if ("localhost".equals(value) || value.endsWith(".localhost") || value.endsWith(".local")) {
            return true;
        }
        if (!IPV4_LITERAL.matcher(value).matches()) {
            return false;
        }
        String[] parts = value.split("\\.");
        int first = Integer.parseInt(parts[0]);
        int second = Integer.parseInt(parts[1]);
        return first == 10 || first == 127 || first == 0
                || (first == 192 && second == 168)
                || (first == 172 && second >= 16 && second <= 31);
    }

    /**
     * 旧版靶场路径里带 /book/、/movie/ 等关键词，换皮站可能没有。
     * 无法判断类型时依次尝试小说、漫画目录接口，成功即确定类型。
     */
    private ParsedPage resolveUnknownKind(ParsedPage page) {
        try {
            loadBookCatalog(new ParsedPage(page.workId(), page.url(), page.target(), PageKind.BOOK));
            return new ParsedPage(page.workId(), page.url(), page.target(), PageKind.BOOK);
        } catch (BusinessException ignored) {
            return new ParsedPage(page.workId(), page.url(), page.target(), PageKind.COMIC);
        }
    }

    /**
     * 解析授权靶场的视频作品。返回的播放列表是完整版 movieurl，而非前端用于试看的 movieurlSk。
     */
    public ComicLabMovieVO parseMovie(String rawUrl) {
        ParsedPage page = parsePage(rawUrl);
        if (page.workId() <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "视频地址缺少作品 id 参数");
        }
        JsonNode movie = loadMovieNode(page);
        String playlist = firstText(movie, "movieurl", "videourl", "playurl", "play_url", "url");
        if (playlist == null || playlist.isBlank()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "视频接口未返回完整播放地址");
        }

        List<String> imageHosts = page.target().getImageHosts();
        ComicLabMovieVO vo = new ComicLabMovieVO();
        vo.setTargetId(page.target().getId());
        vo.setMovieId(page.workId());
        vo.setPageUrl(page.url());
        String movieTitle = firstText(movie, "title", "name");
        vo.setTitle(movieTitle == null || movieTitle.isBlank() ? "视频 " + page.workId() : movieTitle);
        String duration = firstText(movie, "duration", "length");
        vo.setDuration(duration == null ? "" : duration);
        String cover = firstText(movie, "imgurl", "cover", "poster", "thumb");
        vo.setCover(resolveCover(cover == null ? "" : cover, imageHosts));

        String playlistUrl = requireAllowedUrl(resolveMediaUrl(playlist, page), imageHosts);
        vo.setPlaylistUrl(playlistUrl);
        PlaylistStat stat = statPlaylist(playlistUrl, page, imageHosts);
        vo.setSegmentCount(stat.segments());
        vo.setTotalSeconds(stat.seconds());
        return vo;
    }

    /** 流式下载完整版视频，按播放列表顺序写出解密后的 TS 分片。 */
    public void downloadMovie(String rawUrl, OutputStream out) throws IOException {
        ComicLabMovieVO movie = parseMovie(rawUrl);
        ParsedPage page = parsePage(rawUrl);
        int workers = Math.max(1, Math.min(concurrency, 6));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try {
            hlsComicMediaService.writeMediaStream(out, pool, workers, movie.getPlaylistUrl(),
                    page.url(), page.target().getImageHosts());
        } finally {
            pool.shutdownNow();
        }
    }

    /** 抓取视频封面，仅允许白名单图片域名，失败时返回空数组而不阻断下载。 */
    public byte[] fetchCover(ComicLabMovieVO movie) {
        if (movie == null || movie.getCover() == null || movie.getCover().isBlank()) {
            return new byte[0];
        }
        try {
            ParsedPage page = parsePage(movie.getPageUrl());
            List<String> imageHosts = page.target().getImageHosts();
            String url = requireAllowedUrl(movie.getCover(), imageHosts);
            NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(url, page.url());
            if (binary == null || binary.getContent() == null || binary.getContent().length == 0) {
                return new byte[0];
            }
            requireAllowedUrl(binary.getFinalUrl(), imageHosts);
            return binary.getContent().length > 5 * 1024 * 1024 ? new byte[0] : binary.getContent();
        } catch (BusinessException e) {
            log.debug("视频封面获取失败：{}", e.getMessage());
            return new byte[0];
        }
    }

    private JsonNode loadMovieNode(ParsedPage page) {
        JsonNode data = fetchApi(movieApiBase(apiBaseOf(page)),
                "/movie/data/v2/1/" + page.workId() + "/hjm.ojbk", page).path("data");
        JsonNode movie = firstNode(data, "movie", "video", "manhua", "info");
        if (movie == null || !movie.isObject()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "视频接口未返回作品信息");
        }
        return movie;
    }

    /** 视频接口与漫画接口共用 /jbapi 根路径，只是子模块不同。 */
    private String movieApiBase(String apiBase) {
        String base = apiBase == null ? "" : apiBase.replaceAll("/+$", "");
        int index = base.lastIndexOf("/manhua");
        return index >= 0 ? base.substring(0, index) : base;
    }

    /** 读取播放列表的分片数与总时长，用于确认拿到的是完整版而不是试看片段。 */
    private PlaylistStat statPlaylist(String playlistUrl, ParsedPage page, List<String> imageHosts) {
        NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(playlistUrl, page.url());
        if (binary == null || binary.getContent() == null || binary.getContent().length == 0) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "视频播放列表内容为空");
        }
        requireAllowedUrl(binary.getFinalUrl(), imageHosts);
        String text = new String(binary.getContent(), StandardCharsets.UTF_8);
        int segments = 0;
        double seconds = 0;
        for (String line : text.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("#EXTINF:")) {
                continue;
            }
            segments++;
            String value = trimmed.substring("#EXTINF:".length());
            int comma = value.indexOf(',');
            if (comma >= 0) {
                value = value.substring(0, comma);
            }
            try {
                seconds += Double.parseDouble(value.trim());
            } catch (NumberFormatException ignored) {
                // 时长解析失败不影响分片计数
            }
        }
        return new PlaylistStat(segments, seconds);
    }

    /**
     * 重新读取目录并核对每个章节 ID，避免把接口变成任意章节 ID 的下载入口。
     */
    public DownloadArchive createArchive(String rawUrl, List<Long> chapterIds) {
        ParsedPage page = parsePage(rawUrl);
        if (page.workId() <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "当前地址是作品列表页，请先选择具体作品后再下载");
        }
        if (page.kind() == PageKind.UNKNOWN) {
            page = resolveUnknownKind(page);
        }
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

        ComicLabWorkVO catalog = page.kind() == PageKind.BOOK
                ? loadBookCatalog(page) : loadCatalog(page);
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

    /** 小说目录：接口字段是 book 而不是 manhua，章节结构一致。 */
    private ComicLabWorkVO loadBookCatalog(ParsedPage page) {
        JsonNode root = fetchApi(moduleApiBase(apiBaseOf(page), "book"),
                "/datav2/1/" + page.workId() + "/hjm.ojbk", page);
        JsonNode data = root.path("data");
        JsonNode chapterNodes = firstNode(data, "zhangjie", "chapters", "list", "episodes", "items");
        if (chapterNodes == null || !chapterNodes.isArray()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "小说目录接口未返回章节数组");
        }
        if (chapterNodes.size() > MAX_CATALOG_CHAPTERS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "小说章节过多，已停止解析");
        }

        ComicLabWorkVO work = new ComicLabWorkVO();
        work.setTargetId(page.target().getId());
        work.setWorkId(page.workId());
        work.setPageUrl(page.url());
        work.setWorkType("book");
        String workTitle = firstText(firstNode(data, "book", "manhua", "comic", "info"), "title", "name");
        work.setTitle(workTitle == null || workTitle.isBlank() ? "小说 " + page.workId() : workTitle);
        int vipCount = 0;
        for (JsonNode node : chapterNodes) {
            long id = firstLong(node, 0, "id", "chapterid", "chapter_id", "cid");
            if (id <= 0) {
                continue;
            }
            ComicLabWorkVO.Chapter chapter = new ComicLabWorkVO.Chapter();
            chapter.setId(id);
            String chapterName = firstText(node, "name", "title", "chaptername");
            chapter.setTitle(chapterName == null || chapterName.isBlank() ? "章节 " + id : chapterName);
            chapter.setSort(firstInt(node, 0, "sort", "order", "index"));
            chapter.setType(firstInt(node, 0, "type", "chaptertype", "chapter_type"));
            chapter.setPrice(firstInt(node, 0, "price", "amount"));
            chapter.setVip(chapter.getType() == 1);
            if (chapter.getVip()) {
                vipCount++;
            }
            work.getChapters().add(chapter);
        }
        if (work.getChapters().isEmpty()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "当前小说没有可下载章节");
        }
        work.setChapterCount(work.getChapters().size());
        work.setVipCount(vipCount);
        return work;
    }

    /**
     * 小说正文：章节接口只返回 txturl，真正的正文在 .bnc 文件里。
     * 解码后可能是纯文本，也可能是引用正文图片的 &lt;img&gt; 标签。
     */
    private ChapterContent loadBookChapter(ParsedPage page, ComicLabWorkVO.Chapter chapter) {
        JsonNode root = fetchApi(moduleApiBase(apiBaseOf(page), "book"),
                "/data/zjv2/" + chapter.getId() + "/hjm.ojbk", page);
        JsonNode data = root.path("data");
        String txtUrl = firstText(data, "txturl", "txt", "contenturl", "url");
        if (txtUrl == null || txtUrl.isBlank()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "章节「" + chapter.getTitle() + "」没有返回正文地址");
        }

        List<String> imageHosts = page.target().getImageHosts();
        String body = decodeBnc(requireAllowedUrl(resolveMediaUrl(txtUrl, page), imageHosts),
                page, imageHosts);

        List<String> images;
        try {
            images = extractImageUrls(body, page);
        } catch (BusinessException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "该章节正文是图片，但图片域名未授权（" + e.getMessage()
                            + "）；可在「靶场设置」把该域名加入图片域名后重试");
        }
        if (!images.isEmpty()) {
            // 图片型小说：正文本身就是图片，按普通图片章节下载，前端仍按图片阅读
            if (images.size() > MAX_IMAGES_PER_CHAPTER) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "章节「" + chapter.getTitle() + "」超过单章媒体地址数量限制");
            }
            return new ChapterContent(chapter.getId(), chapter.getTitle(), 1, 1, images, null);
        }

        String text = htmlToText(body);
        if (text.isBlank()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "章节「" + chapter.getTitle() + "」正文为空");
        }
        return new ChapterContent(chapter.getId(), chapter.getTitle(), TEXT_CHAPTER, 0, List.of(), text);
    }

    /** .bnc 是 Base64 文本，解码后是 UTF-8 正文或 HTML 片段。 */
    private String decodeBnc(String url, ParsedPage page, List<String> imageHosts) {
        NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(url, page.url());
        requireAllowedUrl(binary.getFinalUrl(), imageHosts);
        byte[] content = binary.getContent();
        if (content == null || content.length == 0) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "小说正文文件内容为空");
        }
        if (content.length > MAX_API_BYTES) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "小说正文文件过大，已停止解析");
        }
        String raw = new String(content, StandardCharsets.UTF_8).trim();
        try {
            byte[] decoded = Base64.getMimeDecoder().decode(raw);
            return decodeText(decoded);
        } catch (IllegalArgumentException e) {
            // 兼容少量未做 Base64 包裹的正文文件
            return raw;
        }
    }

    /** 优先按 UTF-8 解码，出现替换符时回退 GBK，避免老站点正文乱码。 */
    private String decodeText(byte[] bytes) {
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (utf8.indexOf('\uFFFD') >= 0) {
            try {
                return new String(bytes, Charset.forName("GBK"));
            } catch (Exception ignored) {
                // GBK 不可用时继续使用 UTF-8 结果
            }
        }
        return utf8;
    }

    private List<String> extractImageUrls(String body, ParsedPage page) {
        Set<String> urls = new LinkedHashSet<>();
        Matcher matcher = IMG_TAG.matcher(body);
        while (matcher.find()) {
            String url = matcher.group(1).trim();
            if (!url.isEmpty()) {
                urls.add(requireAllowedUrl(resolveMediaUrl(url, page),
                        page.target().getImageHosts()));
            }
        }
        return List.copyOf(urls);
    }

    /** 纯文本正文可能夹带少量 HTML 标签，统一转成便于阅读的纯文本。 */
    private String htmlToText(String body) {
        String text = body
                .replaceAll("(?is)<script.*?</script>", "")
                .replaceAll("(?is)<style.*?</style>", "")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</p>", "\n")
                .replaceAll("<[^>]+>", "");
        text = text.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&");
        return text.replaceAll("\\r\\n?", "\n").replaceAll("\\n{3,}", "\n\n").trim();
    }

    /** 漫画接口固定带 /manhua 后缀，其他模块替换成对应子路径；兼容只配置到 /jbapi 的写法。 */
    private String moduleApiBase(String apiBase, String module) {
        String base = apiBase == null ? "" : apiBase.replaceAll("/+$", "");
        int index = base.lastIndexOf("/manhua");
        if (index >= 0) {
            return base.substring(0, index) + "/" + module;
        }
        if (base.endsWith("/jbapi")) {
            return base + "/" + module;
        }
        return base;
    }

    /** 兼容不同站点对同一语义字段的不同命名。 */
    private static JsonNode firstNode(JsonNode node, String... names) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String name : names) {
            JsonNode child = node.get(name);
            if (child != null && !child.isNull() && !(child.isTextual() && child.asText().isBlank())) {
                return child;
            }
        }
        return null;
    }

    private static String firstText(JsonNode node, String... names) {
        JsonNode child = firstNode(node, names);
        return child == null ? null : child.asText("");
    }

    private static long firstLong(JsonNode node, long fallback, String... names) {
        if (node == null || !node.isObject()) {
            return fallback;
        }
        for (String name : names) {
            JsonNode child = node.get(name);
            if (child == null || child.isNull()) {
                continue;
            }
            if (child.isNumber()) {
                return child.asLong();
            }
            if (child.isTextual() && child.asText().matches("-?\\d+")) {
                return Long.parseLong(child.asText());
            }
        }
        return fallback;
    }

    private static int firstInt(JsonNode node, int fallback, String... names) {
        return (int) firstLong(node, fallback, names);
    }

    /** 媒体地址既可能是逗号分隔字符串，也可能是数组。 */
    private static List<String> splitMediaUrls(JsonNode node) {
        List<String> urls = new ArrayList<>();
        if (node == null) {
            return urls;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                String value = item.asText("").trim();
                if (!value.isEmpty()) {
                    urls.add(value);
                }
            }
            return urls;
        }
        for (String item : node.asText("").split("[,\\n|]")) {
            String value = item.trim();
            if (!value.isEmpty()) {
                urls.add(value);
            }
        }
        return urls;
    }

    /** 部分站点的媒体字段是相对路径，按页面地址补全后再做白名单校验。 */
    private String resolveMediaUrl(String raw, ParsedPage page) {
        String value = raw.trim();
        if (value.startsWith("//")) {
            return "https:" + value;
        }
        if (value.startsWith("/") || !value.matches("(?i)^https?://.*")) {
            try {
                URI base = URI.create(page.url());
                URI resolved = base.resolve(value);
                if (resolved.getScheme() != null) {
                    return resolved.toString();
                }
                return base.getScheme() + "://" + base.getHost()
                        + (base.getPort() == -1 ? "" : ":" + base.getPort()) + value;
            } catch (IllegalArgumentException e) {
                return value;
            }
        }
        return value;
    }

    /** 章节未声明类型时，按媒体后缀推断是图片(1)还是视频(2)。 */
    private static int inferChapterType(List<String> urls) {
        for (String url : urls) {
            String lower = url.toLowerCase();
            if (lower.contains(".m3u8") || lower.contains(".mp4") || lower.contains(".ts")) {
                return 2;
            }
        }
        return 1;
    }

    private ComicLabWorkVO loadCatalog(ParsedPage page) {
        JsonNode root = fetchApi("/datav2/1/" + page.workId() + "/hjm.ojbk", page);
        JsonNode data = root.path("data");
        JsonNode chapterNodes = firstNode(data, "zhangjie", "chapters", "list", "episodes", "items");
        if (chapterNodes == null || !chapterNodes.isArray()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "靶场目录接口未返回章节数组");
        }
        if (chapterNodes.size() > MAX_CATALOG_CHAPTERS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "作品章节过多，已停止解析");
        }

        ComicLabWorkVO work = new ComicLabWorkVO();
        work.setTargetId(page.target().getId());
        work.setWorkId(page.workId());
        work.setPageUrl(page.url());
        work.setWorkType("comic");
        String workTitle = firstText(firstNode(data, "manhua", "comic", "book", "movie", "info"),
                "title", "name");
        work.setTitle(workTitle == null || workTitle.isBlank() ? "作品 " + page.workId() : workTitle);
        int vipCount = 0;
        for (JsonNode node : chapterNodes) {
            long id = firstLong(node, 0, "id", "chapterid", "chapter_id", "cid");
            if (id <= 0) {
                continue;
            }
            ComicLabWorkVO.Chapter chapter = new ComicLabWorkVO.Chapter();
            chapter.setId(id);
            String chapterName = firstText(node, "name", "title", "chaptername");
            chapter.setTitle(chapterName == null || chapterName.isBlank() ? "章节 " + id : chapterName);
            chapter.setSort(firstInt(node, 0, "sort", "order", "index"));
            chapter.setType(firstInt(node, 0, "type", "chaptertype", "chapter_type"));
            chapter.setPrice(firstInt(node, 0, "price", "amount"));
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
        if (page.kind() == PageKind.BOOK) {
            return loadBookChapter(page, chapter);
        }
        JsonNode root = fetchApi("/data/zjv2/" + chapter.getId() + "/hjm.ojbk", page);
        JsonNode data = root.path("data");
        JsonNode mediaNode = firstNode(data, "imgurl", "images", "imgs", "pics", "media", "url");
        List<String> rawUrls = splitMediaUrls(mediaNode);
        Set<String> imageUrls = new LinkedHashSet<>();
        for (String rawUrl : rawUrls) {
            imageUrls.add(requireAllowedUrl(resolveMediaUrl(rawUrl, page),
                    page.target().getImageHosts()));
        }
        if (imageUrls.isEmpty()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "章节「" + chapter.getTitle() + "」没有返回图片或媒体地址");
        }
        if (imageUrls.size() > MAX_IMAGES_PER_CHAPTER) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "章节「" + chapter.getTitle() + "」超过单章媒体地址数量限制");
        }

        int chapterType = firstInt(data, chapter.getType(), "type", "chaptertype", "chapter_type");
        if (chapterType != 1 && chapterType != 2) {
            chapterType = inferChapterType(rawUrls);
        }
        int imageType = firstInt(data, -1, "imgtype", "imagetype");
        if (chapterType != 2 && imageType != 3) {
            // 未声明图片加密类型时按不加密处理，兼容精简版接口
            imageType = 1;
        }
        return new ChapterContent(chapter.getId(), chapter.getTitle(), chapterType,
                imageType, List.copyOf(imageUrls), null);
    }

    private JsonNode fetchApi(String path, ParsedPage page) {
        return fetchApi(apiBaseOf(page), path, page);
    }

    /** 靶场配置了 API 根地址就用配置；新域名没有配置时，按页面同源 /jbapi/manhua 兜底探测。 */
    private String apiBaseOf(ParsedPage page) {
        String apiBase = page.target().getApiBase();
        if (apiBase != null && !apiBase.isBlank()) {
            return apiBase;
        }
        URI uri = parseExternalUri(page.url());
        String origin = uri.getScheme() + "://" + uri.getRawAuthority();
        return origin + "/jbapi/manhua";
    }

    private JsonNode fetchApi(String apiBase, String path, ParsedPage page) {
        String apiHost = URI.create(apiBase).getHost();
        String url = requireAllowedUrl(apiBase + path, apiHost);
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
            String rawData = root.path("data").isTextual() ? root.path("data").asText() : null;
            if (rawData != null && !rawData.isBlank()) {
                JsonNode decoded = decodeApiData(rawData, root.path("enc").asBoolean(false));
                if (decoded != null) {
                    ((ObjectNode) root).set("data", decoded);
                }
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

    /**
     * 兼容同一接口家族常见的几种编码：明文 JSON、Base64、字符反转、二次 Base64、URL 编码。
     * 依次尝试并返回第一个能解析成 JSON 的结果，全部失败返回 null。
     */
    private JsonNode decodeApiData(String raw, boolean encrypted) {
        String value = raw.trim();
        String urlDecoded = urlDecodeQuietly(value);
        List<String> sources = new ArrayList<>();
        sources.add(value);
        if (!urlDecoded.equals(value)) {
            sources.add(urlDecoded);
        }

        List<String> candidates = new ArrayList<>();
        for (String source : sources) {
            if (encrypted) {
                // 主流形态：Base64 → 反转 → Base64，其次是单次 Base64 或直接反转
                String first = base64Decode(source);
                if (first != null) {
                    String reversed = reverseText(first);
                    String second = base64Decode(reversed);
                    if (second != null) {
                        candidates.add(second);
                    }
                    candidates.add(reversed);
                    candidates.add(first);
                }
                candidates.add(source);
                candidates.add(reverseText(source));
            } else {
                // 未标记加密时，先按明文，再尝试常见的几种包裹方式
                candidates.add(source);
                candidates.add(reverseText(source));
                String first = base64Decode(source);
                if (first != null) {
                    candidates.add(first);
                    candidates.add(reverseText(first));
                    String second = base64Decode(reverseText(first));
                    if (second != null) {
                        candidates.add(second);
                    }
                }
            }
        }

        for (String candidate : candidates) {
            JsonNode node = readJsonQuietly(candidate);
            if (node != null) {
                return node;
            }
        }
        return null;
    }

    private JsonNode readJsonQuietly(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = text.trim();
        if (!value.startsWith("{") && !value.startsWith("[")) {
            return null;
        }
        try {
            return objectMapper.readTree(value);
        } catch (IOException e) {
            return null;
        }
    }

    private String base64Decode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new String(Base64.getMimeDecoder().decode(value.trim()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private String reverseText(String value) {
        return new StringBuilder(value).reverse().toString();
    }

    private String urlDecodeQuietly(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    private void buildZip(List<ChapterContent> chapters, ParsedPage page, Path target) throws IOException {
        int workers = Math.max(1, Math.min(concurrency, 6));
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target), StandardCharsets.UTF_8)) {
            for (ChapterContent chapter : chapters) {
                if (chapter.chapterType() == TEXT_CHAPTER) {
                    String entryName = "chapter-" + chapter.id() + "/001.txt";
                    zip.putNextEntry(new ZipEntry(entryName));
                    zip.write(chapter.text().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                } else if (chapter.chapterType() == 2) {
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
            // 未登记域名不再拦截：自动保存后继续解析，后续可直接复用
            target = comicLabTargetService.autoRegister(uri.toString());
        }

        // 优先读标准查询串；新版 UI 会把查询串挂在 hash 后（如 detail.html#?id=123），一并兼容
        String idValue = extractId(uri.getRawQuery());
        if (idValue == null) {
            idValue = extractId(uri.getRawFragment());
        }
        PageKind kind = detectKind(uri.getPath());
        if (idValue == null) {
            // 没有作品 id 时按列表页处理，例如首页 /h5/?cid=26，交由 loadListing 拉取作品清单
            return new ParsedPage(0L, uri.toString(), target, kind);
        }
        if (!idValue.matches("\\d{1,9}")) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "作品地址的 id 参数必须是 1-9 位数字");
        }
        return new ParsedPage(Long.parseLong(idValue), uri.toString(), target, kind);
    }

    /** 按页面路径区分漫画、视频、小说；路径无关键词时返回 UNKNOWN，交由接口探测。 */
    private PageKind detectKind(String path) {
        String value = path == null ? "" : path.toLowerCase();
        if (value.contains("/movie/") || value.contains("/video/")) {
            return PageKind.MOVIE;
        }
        if (value.contains("/book/") || value.contains("/novel/")) {
            return PageKind.BOOK;
        }
        if (value.contains("/comic/") || value.contains("/manhua/")) {
            return PageKind.COMIC;
        }
        return PageKind.UNKNOWN;
    }

    /**
     * 读取列表页/首页的作品清单。分类 id 优先取地址里的 cid，失效时回退到推荐分类。
     */
    private ComicLabWorkVO loadListing(ParsedPage page) {
        if (page.kind() == PageKind.BOOK) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "小说列表页暂不支持解析，请打开具体小说详情页后复制地址");
        }
        URI uri = parseExternalUri(page.url());
        String cid = extractQueryValue(uri.getRawQuery(), "cid");
        List<String> candidates = new ArrayList<>();
        if (cid != null && cid.matches("\\d{1,4}")) {
            candidates.add(cid);
        }
        // 不同换皮站的推荐分类编号可能不同，依次兜底探测
        for (String fallback : LISTING_FALLBACK_CATEGORIES) {
            if (!candidates.contains(fallback)) {
                candidates.add(fallback);
            }
        }

        JsonNode groups = null;
        for (String candidate : candidates) {
            try {
                JsonNode data = fetchApi("/fengleidata/" + candidate + "/hjm.ojbk", page).path("data");
                if (data.isArray() && data.size() > 0) {
                    groups = data;
                    break;
                }
            } catch (BusinessException e) {
                log.debug("列表分类 {} 不可用，尝试下一个分类：{}", candidate, e.getMessage());
            }
        }
        if (groups == null) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "靶场列表接口未返回作品数据");
        }

        String origin = uri.getScheme() + "://" + uri.getHost()
                + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
        List<ComicLabListingItemVO> items = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        outer:
        for (JsonNode group : groups) {
            JsonNode list = group.path("list");
            if (!list.isArray()) {
                continue;
            }
            for (JsonNode node : list) {
                long workId = node.path("id").asLong(0);
                if (workId <= 0 || !seen.add(workId)) {
                    continue;
                }
                ComicLabListingItemVO item = new ComicLabListingItemVO();
                item.setWorkId(workId);
                item.setTitle(node.path("title").asText("作品 " + workId));
                item.setChapterCount(node.path("zhangjieNum").asInt(0));
                item.setPageUrl(origin + "/h5/pages/comic/comic-detail.html?id=" + workId);
                item.setCover(resolveCover(node.path("imgurl").asText(""), page.target().getImageHosts()));
                items.add(item);
                if (items.size() >= MAX_LISTING_WORKS) {
                    break outer;
                }
            }
        }
        if (items.isEmpty()) {
            throw new BusinessException(ResultCode.NOT_FOUND, "列表页没有可解析的作品");
        }

        ComicLabWorkVO result = new ComicLabWorkVO();
        result.setTargetId(page.target().getId());
        result.setWorkId(0L);
        result.setPageUrl(page.url());
        result.setTitle("作品列表（" + items.size() + " 部）");
        result.setChapterCount(0);
        result.setVipCount(0);
        result.setListing(items);
        return result;
    }

    /** 封面只在白名单图片域名下返回，避免把任意地址透传给前端。 */
    private String resolveCover(String rawUrl, List<String> imageHosts) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        try {
            return requireAllowedUrl(rawUrl, imageHosts);
        } catch (BusinessException e) {
            return "";
        }
    }

    /** 读取查询串中的单个参数，取不到返回 null。 */
    private String extractQueryValue(String query, String name) {
        if (query == null || query.isEmpty()) {
            return null;
        }
        for (String pair : query.split("&")) {
            int separator = pair.indexOf('=');
            String key = decodeQuery(separator >= 0 ? pair.substring(0, separator) : pair);
            if (name.equals(key)) {
                return decodeQuery(separator >= 0 ? pair.substring(separator + 1) : "");
            }
        }
        return null;
    }

    /**
     * 从查询串中提取数字 id，出现重复 id 参数视为非法。
     * 兼容 hash 片段形式：fragment 可能形如 "?id=123" 或 "/detail?id=123"。
     */
    private String extractId(String query) {
        if (query == null || query.isEmpty()) {
            return null;
        }
        String normalized = query;
        int questionIndex = normalized.indexOf('?');
        if (questionIndex >= 0) {
            normalized = normalized.substring(questionIndex + 1);
        }
        String idValue = null;
        for (String pair : normalized.split("&")) {
            int separator = pair.indexOf('=');
            String key = decodeQuery(separator >= 0 ? pair.substring(0, separator) : pair);
            if ("id".equals(key)) {
                if (idValue != null) {
                    throw new BusinessException(ResultCode.PARAM_ERROR, "作品地址包含重复 id 参数");
                }
                idValue = decodeQuery(separator >= 0 ? pair.substring(separator + 1) : "");
            }
        }
        return idValue;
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
            String scheme = uri.getScheme();
            if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || uri.getUserInfo() != null) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "仅允许不带用户信息的 http / https 地址");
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

    private record ParsedPage(long workId, String url, ComicLabTargetVO target, PageKind kind) {
    }

    /** 页面类型决定使用哪一套接口：漫画 /manhua、视频 /movie、小说 /book。 */
    private enum PageKind { COMIC, MOVIE, BOOK, UNKNOWN }

    private record ChapterContent(long id, String title, int chapterType, int imageType,
                                  List<String> imageUrls, String text) {
    }

    private record PlaylistStat(int segments, double seconds) {
    }

    private record DecodedImage(int index, byte[] bytes, String extension) {
    }

    public record DownloadArchive(Path path, String filename, int imageCount) {
    }
}
