package com.shownacos.novel.media.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.config.NovelCrawlProperties;
import com.shownacos.novel.media.vo.ComicDetailVO;
import com.shownacos.novel.media.vo.GalleryPreviewVO;
import com.shownacos.novel.media.vo.GalleryTocVO;
import com.shownacos.novel.media.vo.VideoPreviewVO;
import com.shownacos.novel.service.NovelCrawlerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用媒体页面解析：
 * 1. 图集（漫画 / 图片）：提取大图地址与「下一页 / 下一话」链接；
 * 2. 视频：提取 video / source / og:video 以及页面脚本中的 mp4、m3u8 直链。
 *
 * 抓取与 SSRF 校验复用 {@link NovelCrawlerService}，避免重复实现。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaCrawlerService {

    private static final int MAX_IMAGE_PREVIEW = 200;
    private static final int MAX_VIDEO_SOURCES = 10;
    /** 花瓣搜索结果页：页面 HTML 里只有运营位素材，图片走站点搜索接口 */
    private static final Pattern HUABAN_SEARCH_URL =
            Pattern.compile("(?i)^https?://(?:www\\.)?huaban\\.com/search");
    private static final int HUABAN_PAGE_SIZE = 20;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** JSON-LD 中的 images 数组与数组内的图片地址 */
    private static final Pattern JSON_LD_IMAGES = Pattern.compile("\"images\"\\s*:\\s*\\[(.*?)]", Pattern.DOTALL);
    private static final Pattern JSON_LD_URL = Pattern.compile("\"(https?://[^\"]+)\"");
    /** 花瓣图片的缩放后缀，去掉后即为原图 */
    private static final Pattern IMAGE_RESIZE_SUFFIX = Pattern.compile("_fw\\d+webp");
    /** 以图片后缀结尾的直链地址 */
    private static final Pattern IMAGE_FILE_URL = Pattern.compile(
            "(?i)^https?://[^\\s]+\\.(jpe?g|png|webp|gif|bmp|avif|svg)(\\?[^\\s]*)?$");
    private static final int MAX_EMBEDS = 5;
    private static final int MAX_TOC_ITEMS = 500;

    /** 校验多图直链时使用的轻量客户端：只取响应头，不下载图片内容 */
    private static final HttpClient PROBE_CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** 导航 / 功能文案，不能当作目录条目 */
    private static final Pattern NAV_TEXT = Pattern.compile(
            "(?i)^(首页|上一页|下一页|上一章|下一章|上一话|下一话|目录|返回|更多|全部|登录|注册|搜索|排行|分类|顶部|底部|返回顶部|关于我们|联系我们|收藏本站|加入书架|立即阅读)$");

    /** 导航页里属于使用说明 / 工具下载的链接，不是内容站点 */
    private static final Pattern NAV_TOOL_TEXT = Pattern.compile(
            "(?i)^(发布|发布页|谷歌|google|chrome|火狐|firefox|safari|alook|x浏览器|浏览器|vpn|tg|telegram|邮箱|投稿|联系|客服|版权|免责|广告|合作|友情链接)");

    /** 导航类容器，链接不作为目录条目 */
    private static final Pattern NOISE_CLASS = Pattern.compile(
            "(?i)(navbar|nav-|menu|header|footer|sidebar|breadcrumb|pagination|pagelist|copyright)");

    /** 目录条目常见的列表容器 */
    private static final String[] CONTAINER_TAGS = {"li", "dd", "tr", "article", "p"};

    private static final Pattern CONTAINER_CLASS = Pattern.compile(
            "(?i)(item|list|chapter|pic|album|manga|gallery|card|book|comic|photo|thumb)");

    /** 章节标题特征，例如「第 12 话」「第3章」「第100回」 */
    private static final Pattern CHAPTER_TEXT = Pattern.compile(
            "第?\\s*[0-9零〇一二三四五六七八九十百千两]+\\s*[话話章卷集回节節期篇]");

    private static final Pattern CHAPTER_NUMBER = Pattern.compile(
            "第?\\s*([0-9]+)\\s*[话話章卷集回节節期篇]");

    private static final int MAX_CHAPTERS = 2000;

    /** 图片懒加载属性，按优先级依次尝试 */
    private static final String[] IMAGE_ATTRS = {
            "src", "data-src", "data-original", "data-lazy-src", "data-echo",
            "data-url", "data-actualsrc", "data-original-src", "data-lazyload"
    };

    private static final Pattern IMAGE_EXTENSION = Pattern.compile("(?i)\\.(jpe?g|png|gif|webp|bmp|avif)(?:[?#]|$)");
    private static final Pattern VIDEO_EXTENSION = Pattern.compile("(?i)\\.(mp4|webm|mov|m3u8)(?:[?#]|$)");

    /** JS 渲染站点的图片只出现在内联数据里，页面没有任何 img 时兜底从脚本中提取 */
    private static final Pattern IMAGE_IN_SCRIPT = Pattern.compile(
            "https?://[^\"'\\s\\\\<>]+?\\.(?:jpe?g|png|webp|gif|avif|bmp)(?:\\?[^\"'\\s\\\\<>]*)?",
            Pattern.CASE_INSENSITIVE);

    /** 明显的站点资源噪音，不能当作内容图 */
    private static final Pattern IMAGE_NOISE = Pattern.compile(
            "(?i)(icon|logo|avatar|emoji|sprite|placeholder|blank|pixel|qrcode|share|loading|spinner)");

    /** 站点运营位 / 广告素材，不属于用户要的图片内容 */
    private static final Pattern ASSET_HOST_NOISE = Pattern.compile(
            "(?i)(dancf\\.com|grocery-cdn|/market-operations/|/content-assembly/)");

    /** 推荐位 / 侧栏 / 评论等区域，其中的图片不属于正文 */
    private static final Pattern NOISE_CONTAINER = Pattern.compile(
            "(?i)(^|[-_ ])(relat|related|recommend|tuijian|hot|rank|guess|like|sidebar|aside|comment|footer|header|nav|navbar|menu|banner|copyright|lxg)([-_ ]|$)");

    /** 常见反爬 / 人机验证特征 */
    private static final Pattern BOT_CHALLENGE = Pattern.compile(
            "(?i)(eo_bot|__jsl|acw_sc|cf_chl|_0x[0-9a-f]{4,}|document\\.cookie\\s*=\\s*['\"][^'\"]{20,})");

    /** VIP / 付费墙提示：这类内容服务端拿不到图片，需要换源找公开版本 */
    private static final Pattern PAYWALL = Pattern.compile(
            "(VIP会员|开通VIP|VIP专享|会员专享|充值|付费阅读|付费内容|购买本章|解锁本章|购买后|金币|"
                    + "订阅后可看|升级会员|加入会员|仅限会员|积分不足|余额不足)");

    /** 下一页 / 下一话链接文案 */
    private static final Pattern NEXT_TEXT = Pattern.compile(
            "(下一页|下页|下一頁|下一话|下一話|下一章|下一回|后一页|後一頁|next|›|»|>)");

    /** 排除上一页 / 目录等干扰文案 */
    private static final Pattern PREV_TEXT = Pattern.compile("(上一页|上一頁|上一话|上一章|上一回|prev|‹|«|<)");

    /** 从脚本中兜底提取视频直链 */
    private static final Pattern SCRIPT_VIDEO = Pattern.compile(
            "https?://[^\"'\\s\\\\<>]+\\.(?:mp4|webm|mov|m3u8)(?:\\?[^\"'\\s\\\\<>]*)?");

    private final NovelCrawlerService crawler;
    private final NovelCrawlProperties crawlProperties;
    private final MediaSessionService sessionService;

    /**
     * 解析图集页面：返回当前页图片与下一页地址。
     * 若地址本身就是图片文件，按单图直链处理。
     */
    public GalleryPreviewVO parseGallery(String url) {
        if (isImageFileUrl(url)) {
            return previewFromUrls(List.of(url));
        }
        // 花瓣搜索结果页由 JS 动态渲染，改走站点搜索接口，避免抓到运营位素材
        GalleryPreviewVO huaban = parseHuabanSearch(url);
        if (huaban != null) {
            return huaban;
        }
        NovelCrawlerService.FetchResult fetched = crawler.fetch(url);
        Document doc = fetched.getDocument();
        String pageUrl = fetched.getFinalUrl();

        GalleryPreviewVO vo = new GalleryPreviewVO();
        vo.setTitle(extractTitle(doc, "图集"));
        vo.setPageUrl(pageUrl);
        vo.setImages(extractImages(doc, pageUrl));

        String origin = originOf(pageUrl);
        String nextPage = findNextPageUrl(doc, pageUrl);
        if (nextPage != null && nextPage.equals(pageUrl)) {
            nextPage = null;
        }
        vo.setNextPageUrl(nextPage);
        if (nextPage != null && originOf(nextPage) != null && !originOf(nextPage).equals(origin)) {
            vo.getWarnings().add("下一页跳转到其他站点：" + originOf(nextPage));
        }
        if (vo.getImages().isEmpty()) {
            if (looksLikeBotChallenge(doc)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "该站点启用了人机验证（反爬），服务端拿不到页面内容。请在浏览器打开页面，右键图片「复制图片地址」，一行一个粘贴到解析输入框");
            }
            // 需要登录的站点：未登录时页面里只有登录引导，识别不到正文图片
            if (looksLikeLoginPage(doc)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "该地址返回的是登录页（页面里有密码输入框）。该站点需要登录才能看图，"
                                + "请先在「需要登录的站点」里登录或粘贴 Cookie，再解析作品页");
            }
            // VIP / 付费内容：拿不到图片属于站点的付费限制，建议换源找公开版本
            if (looksLikePaywall(doc)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "该章节是 VIP / 付费内容（页面出现「充值 / 开通会员 / 购买」等提示），服务端拿不到图片。"
                                + "可点下方「换源」用作品名到其他公开站点找免费版本；付费内容不做破解");
            }
            if (sessionService.hasSession(pageUrl)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "已带登录 Cookie 访问，但页面里仍未识别到图片，登录态可能已失效。"
                                + "请在「需要登录的站点」里重新保存 Cookie 并点「验证登录态」后重试");
            }
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未在页面中识别到图片，请确认网址是漫画 / 图集内容页（而非目录页），"
                            + "或该资源需要登录才能查看——可先在「需要登录的站点」里保存登录 Cookie");
        }
        vo.setImageCount(vo.getImages().size());
        if (nextPage != null) {
            vo.getWarnings().add("检测到下一页，可在下载时自动连续抓取");
        }
        return vo;
    }

    /**
     * 解析目录页：把漫画 / 图片站点列表页里的多个作品（或章节）一次性提取出来。
     */
    public GalleryTocVO parseGalleryToc(String url) {
        NovelCrawlerService.FetchResult fetched = crawler.fetch(url);
        Document doc = fetched.getDocument();
        String pageUrl = fetched.getFinalUrl();

        GalleryTocVO vo = new GalleryTocVO();
        vo.setTitle(extractTitle(doc, "目录"));
        vo.setPageUrl(pageUrl);

        String host = hostOf(pageUrl);
        Set<String> seen = new LinkedHashSet<>();
        Map<String, List<Element>> groups = new LinkedHashMap<>();

        for (Element anchor : doc.select("a[href]")) {
            if (isInsideNoise(anchor)) {
                continue;
            }
            String href = anchor.attr("href").trim();
            if (href.isEmpty() || href.startsWith("javascript:") || href.startsWith("#")) {
                continue;
            }
            String text = anchorLabel(anchor);
            if (text.length() < 2 || text.length() > 80 || NAV_TEXT.matcher(text).matches()) {
                continue;
            }
            String full = absolutize(pageUrl, href);
            if (full == null || full.equals(pageUrl) || !host.equals(hostOf(full))) {
                continue;
            }
            Element container = findTocContainer(anchor);
            String key = container == null ? "root" : container.tagName() + "|" + container.className();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(anchor);
        }

        // 同一个列表容器的链接数量最多，通常就是目录本身；带缩略图的容器优先级更高，避免选到导航菜单
        List<Element> best = List.of();
        int bestScore = -1;
        for (List<Element> group : groups.values()) {
            int withImage = 0;
            for (Element anchor : group) {
                if (anchor.selectFirst("img") != null) {
                    withImage++;
                }
            }
            int score = withImage * 1000 + group.size();
            if (score > bestScore) {
                bestScore = score;
                best = group;
            }
        }
        if (best.size() < 2) {
            // 站点导航页：没有同域目录条目，但页面上有很多外链，按链接列出来供选择
            List<GalleryTocVO.ItemVO> navItems = collectNavigationItems(doc, pageUrl);
            if (navItems.size() >= 3) {
                vo.setItems(navItems);
                vo.setItemCount(navItems.size());
                vo.getWarnings().add("该页面是站点导航，列出的是页面上的链接，点开任意一项继续解析");
                return vo;
            }
            if (looksLikeLoginPage(doc)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "该地址返回的是登录页，该站点需要登录才能查看目录。"
                                + "请先在「需要登录的站点」里登录或粘贴 Cookie 后重试");
            }
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未在该页面识别到目录条目，请确认网址是该站点的目录（列表）页");
        }

        for (Element anchor : best) {
            String full = absolutize(pageUrl, anchor.attr("href").trim());
            if (full == null || !seen.add(full) || vo.getItems().size() >= MAX_TOC_ITEMS) {
                continue;
            }
            GalleryTocVO.ItemVO item = new GalleryTocVO.ItemVO();
            item.setTitle(truncate(anchorLabel(anchor), 120));
            item.setUrl(full);
            item.setCover(findCover(anchor, pageUrl));
            vo.getItems().add(item);
        }
        if (vo.getItems().isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "目录条目去重后为空，请尝试打开具体作品页");
        }
        // 同域目录条目太少时，多半是导航站：改用页面外链作为可选项
        if (vo.getItems().size() < 3) {
            List<GalleryTocVO.ItemVO> navItems = collectNavigationItems(doc, pageUrl);
            if (navItems.size() >= 3 && navItems.size() > vo.getItems().size()) {
                vo.getItems().clear();
                vo.getItems().addAll(navItems);
                vo.setItemCount(navItems.size());
                vo.getWarnings().add("该页面是站点导航，列出的是页面上的链接，点开任意一项继续解析");
            }
        }
        vo.setItemCount(vo.getItems().size());
        if (vo.getItems().size() >= MAX_TOC_ITEMS) {
            vo.getWarnings().add("目录条目过多，仅返回前 " + MAX_TOC_ITEMS + " 项");
        }
        return vo;
    }

    /**
     * 站点导航页兜底：把页面上的外链收集成条目，供用户选择后再继续解析。
     * 导航站通常只有一个域名，链接全指向其他站点，按同域规则会一条也识别不到。
     */
    private List<GalleryTocVO.ItemVO> collectNavigationItems(Document doc, String pageUrl) {
        List<GalleryTocVO.ItemVO> items = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Element anchor : doc.select("a[href]")) {
            if (isInsideNoise(anchor)) {
                continue;
            }
            String href = anchor.attr("href").trim();
            if (href.isEmpty() || href.startsWith("javascript:") || href.startsWith("#")) {
                continue;
            }
            String text = anchorLabel(anchor);
            // 去掉【】等装饰前缀后再判断是否为工具类链接
            String clean = text.replaceAll("^[【\\[（(「『\\s]+", "");
            if (text.length() < 2 || text.length() > 40
                    || NAV_TEXT.matcher(text).matches() || NAV_TOOL_TEXT.matcher(clean).find()) {
                continue;
            }
            String full = absolutize(pageUrl, href);
            if (full == null || full.equals(pageUrl) || !seen.add(full)) {
                continue;
            }
            GalleryTocVO.ItemVO item = new GalleryTocVO.ItemVO();
            item.setTitle(truncate(text, 60));
            item.setUrl(full);
            item.setCover(findCover(anchor, pageUrl));
            items.add(item);
            if (items.size() >= 120) {
                break;
            }
        }
        return items;
    }

    private boolean isInsideNoise(Element anchor) {
        Element current = anchor;
        for (int depth = 0; depth < 6 && current != null; depth++) {
            String tag = current.tagName();
            if ("nav".equals(tag) || "header".equals(tag) || "footer".equals(tag) || "aside".equals(tag)) {
                return true;
            }
            String marker = current.className() + " " + current.id();
            if (!marker.isBlank() && NOISE_CLASS.matcher(marker).find()) {
                return true;
            }
            current = current.parent();
        }
        return false;
    }

    /** 链接文案：纯图片链接用 alt / title 兜底 */
    private String anchorLabel(Element anchor) {
        String text = anchor.text().replaceAll("\\s+", " ").trim();
        if (text.length() >= 2) {
            return text;
        }
        Element img = anchor.selectFirst("img");
        String alt = img == null ? "" : img.attr("alt");
        String imgTitle = img == null ? "" : img.attr("title");
        return firstNonEmpty(alt, anchor.attr("title"), imgTitle).replaceAll("\\s+", " ").trim();
    }

    private Element findTocContainer(Element anchor) {
        Element current = anchor;
        for (int depth = 0; depth < 4 && current != null; depth++) {
            Element parent = current.parent();
            if (parent == null || "body".equals(parent.tagName()) || "html".equals(parent.tagName())) {
                return null;
            }
            if (isContainerTag(parent.tagName()) || CONTAINER_CLASS.matcher(parent.className()).find()) {
                return parent;
            }
            current = parent;
        }
        return null;
    }

    private boolean isContainerTag(String tag) {
        for (String candidate : CONTAINER_TAGS) {
            if (candidate.equals(tag)) {
                return true;
            }
        }
        return false;
    }

    private String findCover(Element anchor, String pageUrl) {
        Element img = anchor.selectFirst("img");
        if (img == null) {
            Element container = findTocContainer(anchor);
            img = container == null ? null : container.selectFirst("img");
        }
        if (img == null) {
            return null;
        }
        String candidate = firstAttribute(img);
        if (candidate == null || candidate.startsWith("data:")) {
            return null;
        }
        return absolutize(pageUrl, candidate);
    }

    private String hostOf(String url) {
        try {
            String host = java.net.URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    /**
     * 解析漫画作品详情页：提取封面与章节列表，便于从目录进入具体漫画后按话阅读。
     */
    public ComicDetailVO parseComicChapters(String url) {
        NovelCrawlerService.FetchResult fetched = crawler.fetch(url);
        Document doc = fetched.getDocument();
        String pageUrl = fetched.getFinalUrl();

        ComicDetailVO vo = new ComicDetailVO();
        vo.setTitle(extractTitle(doc, "漫画"));
        vo.setPageUrl(pageUrl);
        vo.setCover(extractPoster(doc, pageUrl));

        String host = hostOf(pageUrl);
        List<Element> chapterAnchors = new ArrayList<>();
        Map<String, List<Element>> groups = new LinkedHashMap<>();

        for (Element anchor : doc.select("a[href]")) {
            if (isInsideNoise(anchor)) {
                continue;
            }
            String href = anchor.attr("href").trim();
            if (href.isEmpty() || href.startsWith("javascript:") || href.startsWith("#")) {
                continue;
            }
            String text = anchor.text().replaceAll("\\s+", " ").trim();
            if (text.isEmpty() || text.length() > 60 || !CHAPTER_TEXT.matcher(text).find()) {
                continue;
            }
            String full = absolutize(pageUrl, href);
            if (full == null || full.equals(pageUrl) || !host.equals(hostOf(full))) {
                continue;
            }
            chapterAnchors.add(anchor);
            Element container = findTocContainer(anchor);
            String key = container == null ? "root" : container.tagName() + "|" + container.className();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(anchor);
        }

        if (chapterAnchors.isEmpty()) {
            if (looksLikeLoginPage(doc)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "该地址返回的是登录页，该站点需要登录才能查看章节。"
                                + "请先在「需要登录的站点」里登录或粘贴 Cookie 后重试");
            }
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未识别到章节列表，请确认该页面是漫画的作品详情页（含章节列表）");
        }

        List<Element> best = List.of();
        for (List<Element> group : groups.values()) {
            if (group.size() > best.size()) {
                best = group;
            }
        }

        // 章节链接最集中的容器里，通常还混有「序章 / 番外」等标题，一并带上
        List<Element> candidates = chapterAnchors;
        Element container = best.isEmpty() ? null : findTocContainer(best.get(0));
        if (container != null) {
            List<Element> expanded = new ArrayList<>();
            for (Element anchor : container.select("a[href]")) {
                if (isInsideNoise(anchor)) {
                    continue;
                }
                String href = anchor.attr("href").trim();
                if (href.isEmpty() || href.startsWith("javascript:") || href.startsWith("#")) {
                    continue;
                }
                String text = anchor.text().replaceAll("\\s+", " ").trim();
                if (text.isEmpty() || text.length() > 60 || NAV_TEXT.matcher(text).matches()) {
                    continue;
                }
                String full = absolutize(pageUrl, href);
                if (full == null || full.equals(pageUrl) || !host.equals(hostOf(full))) {
                    continue;
                }
                expanded.add(anchor);
            }
            if (expanded.size() > best.size()) {
                candidates = expanded;
            }
        }

        Set<String> seen = new LinkedHashSet<>();
        List<ComicDetailVO.Chapter> chapters = new ArrayList<>();
        for (Element anchor : candidates) {
            String full = absolutize(pageUrl, anchor.attr("href").trim());
            if (full == null || !seen.add(full) || chapters.size() >= MAX_CHAPTERS) {
                continue;
            }
            ComicDetailVO.Chapter chapter = new ComicDetailVO.Chapter();
            chapter.setTitle(truncate(anchor.text().replaceAll("\\s+", " ").trim(), 80));
            chapter.setUrl(full);
            chapters.add(chapter);
        }
        if (chapters.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "章节列表为空，请尝试其他漫画站点");
        }

        // 部分站点按倒序给出章节，统一调整为从第 1 话开始
        int first = chapterNumber(chapters.get(0).getTitle());
        int last = chapterNumber(chapters.get(chapters.size() - 1).getTitle());
        if (first > 0 && last > 0 && first > last) {
            Collections.reverse(chapters);
        }

        vo.setChapters(chapters);
        vo.setChapterCount(chapters.size());
        if (chapters.size() >= MAX_CHAPTERS) {
            vo.getWarnings().add("章节过多，仅返回前 " + MAX_CHAPTERS + " 话");
        }
        return vo;
    }

    private int chapterNumber(String title) {
        Matcher matcher = CHAPTER_NUMBER.matcher(title);
        if (!matcher.find()) {
            return -1;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * 解析视频页面：返回可播放 / 下载的地址。
     */
    public VideoPreviewVO parseVideo(String url) {
        NovelCrawlerService.FetchResult fetched = crawler.fetch(url);
        Document doc = fetched.getDocument();
        String pageUrl = fetched.getFinalUrl();

        VideoPreviewVO vo = new VideoPreviewVO();
        vo.setTitle(extractTitle(doc, "视频"));
        vo.setPageUrl(pageUrl);
        vo.setPoster(extractPoster(doc, pageUrl));

        Set<String> seen = new LinkedHashSet<>();
        addVideoSources(vo, seen, doc, pageUrl);
        collectScriptSources(vo, seen, doc, pageUrl);
        collectEmbeds(vo, doc, pageUrl);

        if (vo.getSources().isEmpty() && vo.getEmbeds().isEmpty()) {
            if (looksLikeBotChallenge(doc)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "该站点启用了人机验证（反爬），服务端拿不到页面内容。可在浏览器打开页面，复制视频直链（mp4 / m3u8）粘贴到解析输入框直接播放");
            }
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未识别到可播放的视频地址，该页面可能使用加密播放器或需要登录。可在浏览器复制视频直链（mp4 / m3u8）粘贴到输入框直接播放");
        }
        boolean hasPlayable = vo.getSources().stream().anyMatch(item -> Boolean.TRUE.equals(item.getDownloadable()));
        if (!hasPlayable) {
            vo.getWarnings().add("仅识别到 m3u8 分片流，当前版本不支持直接下载，可复制地址用播放器观看");
        }
        return vo;
    }

    /**
     * 下载单张图片，携带页面地址作为 Referer 规避防盗链。
     */
    public NovelCrawlerService.BinaryResult downloadImage(String imageUrl, String referer) {
        return crawler.fetchBinary(imageUrl, referer);
    }

    // ------------------------------------------------------------------------------
    // 图集解析
    // ------------------------------------------------------------------------------

    /**
     * 花瓣搜索结果页专用：直接调用站点搜索接口拿 pin 列表。
     * 页面 HTML 里只有运营位素材，普通 <img> 提取会得到一堆横幅图。
     */
    private GalleryPreviewVO parseHuabanSearch(String url) {
        if (!HUABAN_SEARCH_URL.matcher(url).find()) {
            return null;
        }
        String keyword = queryParam(url, "q");
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        int page = 1;
        String pageParam = queryParam(url, "page");
        if (pageParam != null) {
            try {
                page = Math.max(1, Integer.parseInt(pageParam));
            } catch (NumberFormatException ignored) {
                page = 1;
            }
        }
        String apiUrl = "https://huaban.com/v3/search/pins?q="
                + URLEncoder.encode(keyword, StandardCharsets.UTF_8)
                + "&page=" + page + "&per_page=" + HUABAN_PAGE_SIZE;
        try {
            NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(apiUrl, "https://huaban.com/");
            JsonNode root = objectMapper.readTree(binary.getContent());
            List<GalleryPreviewVO.ImageItemVO> images = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (JsonNode pin : root.path("pins")) {
                String fileUrl = pin.path("file").path("url").asText("");
                if (fileUrl.isBlank() || !fileUrl.startsWith("http") || !seen.add(fileUrl)) {
                    continue;
                }
                GalleryPreviewVO.ImageItemVO item = new GalleryPreviewVO.ImageItemVO();
                item.setUrl(fileUrl);
                item.setLazy(Boolean.FALSE);
                images.add(item);
                if (images.size() >= MAX_IMAGE_PREVIEW) {
                    break;
                }
            }
            if (images.isEmpty()) {
                return null;
            }
            GalleryPreviewVO vo = new GalleryPreviewVO();
            vo.setTitle(keyword + " - 花瓣搜索结果");
            vo.setPageUrl(url);
            vo.setImages(images);
            vo.setImageCount(images.size());
            vo.setNextPageUrl(withPageParam(url, page + 1));
            return vo;
        } catch (Exception e) {
            log.warn("花瓣搜索接口解析失败：{}", e.getMessage());
            return null;
        }
    }

    /** 把地址里的 page 参数替换成指定页码，没有则追加（保持原有编码不变） */
    private String withPageParam(String url, int page) {
        try {
            String base = url.replaceAll("([?&])page=\\d+", "$1")
                    .replaceAll("([?&])$", "")
                    .replaceAll("\\?&", "?")
                    .replaceAll("&&", "&");
            return base + (base.contains("?") ? "&" : "?") + "page=" + page;
        } catch (Exception e) {
            return null;
        }
    }

    /** 读取地址中的查询参数（自动按 UTF-8 解码） */
    private String queryParam(String url, String name) {
        try {
            String query = URI.create(url).getRawQuery();
            if (query == null) {
                return null;
            }
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                String key = eq >= 0 ? pair.substring(0, eq) : pair;
                if (key.equals(name)) {
                    String value = eq >= 0 ? pair.substring(eq + 1) : "";
                    value = URLDecoder.decode(value, StandardCharsets.UTF_8);
                    // 兼容被二次编码的地址，例如 %25E6%25B8%2585
                    if (value.matches(".*%[0-9A-Fa-f]{2}.*")) {
                        try {
                            value = URLDecoder.decode(value, StandardCharsets.UTF_8);
                        } catch (IllegalArgumentException ignored) {
                            // 保留一次解码的结果
                        }
                    }
                    return value;
                }
            }
        } catch (IllegalArgumentException e) {
            // 地址不合法交给上层报错
        }
        return null;
    }

    /**
     * 直接使用用户提供的图片直链组装结果：反爬 / 纯 JS 页面无法抓取时，可手动复制图片地址。
     */
    public GalleryPreviewVO previewFromUrls(List<String> urls) {
        GalleryPreviewVO vo = new GalleryPreviewVO();
        vo.setTitle("图片直链");
        vo.setPageUrl("");
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : urls) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                seen.add(crawler.validateAndNormalize(raw.trim()));
            } catch (BusinessException e) {
                // 非法地址直接忽略
            }
            if (seen.size() >= MAX_IMAGE_PREVIEW) {
                break;
            }
        }
        if (seen.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "没有可用的图片地址，请确认链接以 http/https 开头");
        }
        List<String> candidates = new ArrayList<>(seen);
        List<Boolean> isImage = probeImageUrls(candidates);
        List<GalleryPreviewVO.ImageItemVO> images = new ArrayList<>();
        int ignored = 0;
        for (int i = 0; i < candidates.size(); i++) {
            if (!isImage.get(i)) {
                ignored++;
                continue;
            }
            GalleryPreviewVO.ImageItemVO item = new GalleryPreviewVO.ImageItemVO();
            item.setUrl(candidates.get(i));
            item.setLazy(Boolean.FALSE);
            images.add(item);
        }
        if (images.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "这些地址返回的不是图片（多为网页地址）。请在浏览器里右键图片选择「复制图片地址」，"
                            + "图片地址一行一个粘贴到解析输入框即可");
        }
        if (ignored > 0) {
            vo.getWarnings().add("已忽略 " + ignored + " 个非图片地址");
        }
        vo.setImages(images);
        vo.setImageCount(images.size());
        return vo;
    }

    /** 并发校验地址是否为图片资源，只读取响应头，不下载内容 */
    private List<Boolean> probeImageUrls(List<String> urls) {
        int threads = Math.min(4, urls.size());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Boolean>> futures = new ArrayList<>(urls.size());
            for (String url : urls) {
                futures.add(pool.submit(() -> isImageResource(url)));
            }
            List<Boolean> result = new ArrayList<>(urls.size());
            for (Future<Boolean> future : futures) {
                try {
                    result.add(future.get());
                } catch (Exception e) {
                    result.add(Boolean.FALSE);
                }
            }
            return result;
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean isImageResource(String url) {
        try {
            HttpRequest head = probeRequest(url).method("HEAD", HttpRequest.BodyPublishers.noBody()).build();
            HttpResponse<Void> response = PROBE_CLIENT.send(head, HttpResponse.BodyHandlers.discarding());
            String type = response.headers().firstValue("content-type").orElse("");
            if (response.statusCode() < 400 && !type.isBlank()) {
                return isImageType(type);
            }
            // 部分 CDN 不支持 HEAD，退回只取 1 字节的 Range 请求
            HttpRequest ranged = probeRequest(url)
                    .header("Range", "bytes=0-0")
                    .method("GET", HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<InputStream> partial = PROBE_CLIENT.send(ranged, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = partial.body()) {
                return partial.statusCode() < 400
                        && isImageType(partial.headers().firstValue("content-type").orElse(""));
            }
        } catch (Exception e) {
            log.debug("图片直链校验失败：{}（{}）", url, e.getMessage());
            return false;
        }
    }

    private HttpRequest.Builder probeRequest(String url) {
        // 部分 CDN 会拒绝「Referer 指向图片自身」的请求，这里不携带 Referer
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("User-Agent", sessionService.userAgentForUrl(url, crawlProperties.getUserAgent()))
                .header("Accept", "image/*,*/*;q=0.8");
        String cookie = sessionService.cookieHeaderForUrl(url);
        if (cookie != null && !cookie.isBlank()) {
            builder.header("Cookie", cookie);
        }
        return builder;
    }

    private boolean isImageType(String contentType) {
        String type = contentType == null ? "" : contentType.trim().toLowerCase(Locale.ROOT);
        return type.startsWith("image/");
    }

    /** 服务器返回的极小混淆页面通常是人机验证 / 反爬挑战 */
    private boolean looksLikeBotChallenge(Document doc) {
        String html = doc.outerHtml();
        if (html.length() > 20000) {
            return false;
        }
        return BOT_CHALLENGE.matcher(html).find();
    }

    /** 页面里有密码输入框，说明抓到的其实是登录页（未登录或登录态已失效） */
    private boolean looksLikeLoginPage(Document doc) {
        return doc.selectFirst("form input[type=password]") != null;
    }

    /** 页面出现充值 / 会员 / 购买提示，说明是 VIP 付费墙内容 */
    private boolean looksLikePaywall(Document doc) {
        String text = doc.text();
        return text != null && !text.isBlank() && PAYWALL.matcher(text).find();
    }

    /**
     * 页面概要：换源检索时用来确定作品名，并判断是否被登录 / 付费挡住。
     */
    public WorkSummary describe(String url) {
        NovelCrawlerService.FetchResult fetched = crawler.fetch(url);
        Document doc = fetched.getDocument();
        return new WorkSummary(extractTitle(doc, ""), fetched.getFinalUrl(),
                looksLikePaywall(doc), looksLikeLoginPage(doc));
    }

    /**
     * 页面概要结果。
     *
     * @param title     页面标题
     * @param pageUrl   最终地址
     * @param paywalled 是否 VIP / 付费内容
     * @param loginPage 是否登录页
     */
    public record WorkSummary(String title, String pageUrl, boolean paywalled, boolean loginPage) {
    }

    /** 花瓣等站点给的是固定宽度缩略图，去掉缩放后缀可拿到原图 */
    private String upgradeImageUrl(String url) {
        if (url == null || !url.contains("huaban")) {
            return url;
        }
        return IMAGE_RESIZE_SUFFIX.matcher(url).replaceFirst("");
    }

    /** 以常见图片后缀结尾的地址直接按图片资源处理 */
    private boolean isImageFileUrl(String url) {
        return url != null && IMAGE_FILE_URL.matcher(url.trim()).matches();
    }

    private List<GalleryPreviewVO.ImageItemVO> extractImages(Document doc, String pageUrl) {
        List<ImageCandidate> all = new ArrayList<>();
        List<ImageCandidate> structured = new ArrayList<>();
        Map<String, List<ImageCandidate>> groups = new LinkedHashMap<>();

        for (Element element : doc.select("img, picture source")) {
            String candidate = element.hasAttr("srcset")
                    ? firstSrcsetUrl(element.attr("srcset"))
                    : firstAttribute(element);
            if (candidate == null || candidate.startsWith("data:")) {
                continue;
            }
            if (isNoiseImage(element, candidate) || isInsideContentNoise(element)) {
                continue;
            }
            String full = absolutize(pageUrl, candidate);
            if (full == null) {
                continue;
            }

            // 缩略图外层常包着原图链接，优先使用原图
            String enlarged = findEnlargedImage(element, pageUrl);
            ImageCandidate item = new ImageCandidate(element, enlarged != null ? enlarged : full);
            all.add(item);
            Element container = findImageContainer(element);
            String key = container == null
                    ? "root"
                    : container.tagName() + "|" + container.className() + "|" + container.id();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(item);
        }

        // 部分站点（如花瓣）页面里没有正文 img，原图只放在 JSON-LD 结构化数据中
        for (Element script : doc.select("script[type=application/ld+json]")) {
            String json = script.data();
            if (!json.contains("\"images\"")) {
                continue;
            }
            Matcher arrayMatcher = JSON_LD_IMAGES.matcher(json);
            while (arrayMatcher.find()) {
                Matcher urlMatcher = JSON_LD_URL.matcher(arrayMatcher.group(1));
                while (urlMatcher.find()) {
                    String full = absolutize(pageUrl, urlMatcher.group(1));
                    if (full == null) {
                        continue;
                    }
                    structured.add(new ImageCandidate(script, upgradeImageUrl(full)));
                }
            }
        }

        // 页面上的图很少（图片由脚本渲染、或列表数据在脚本里）时，从内联数据里补一批候选
        if (all.size() < 3) {
            List<ImageCandidate> fromScript = new ArrayList<>();
            for (Element script : doc.select("script")) {
                String data = script.data();
                if (data.length() < 60) {
                    continue;
                }
                Matcher inline = IMAGE_IN_SCRIPT.matcher(data.replace("\\/", "/"));
                while (inline.find()) {
                    String raw = inline.group();
                    if (IMAGE_NOISE.matcher(raw).find()) {
                        continue;
                    }
                    String full = absolutize(pageUrl, raw);
                    if (full != null) {
                        fromScript.add(new ImageCandidate(script, full));
                    }
                }
            }
            if (!fromScript.isEmpty()) {
                all.addAll(fromScript);
                groups.put("script", fromScript);
            }
        }

        // 结构化数据通常就是正文图片，优先使用；否则再按页面图片分组挑最集中的容器
        List<ImageCandidate> best = List.of();
        for (List<ImageCandidate> group : groups.values()) {
            if (group.size() > best.size()) {
                best = group;
            }
        }
        List<ImageCandidate> chosen;
        // 花瓣的画板 / 搜索 / 采集页：结构化数据里往往只有封面，正文是整片图片墙
        boolean huabanWall = pageUrl != null && pageUrl.contains("huaban.com") && all.size() >= 3;
        if (huabanWall) {
            chosen = new ArrayList<>(structured);
            chosen.addAll(all);
        } else if (structured.size() >= 2) {
            chosen = structured;
        } else if (best.size() >= 3) {
            // 页面里有一整片图片墙（画板 / 搜索结果）时，两边的图都收
            chosen = new ArrayList<>(structured);
            chosen.addAll(best);
        } else if (!structured.isEmpty()) {
            chosen = structured;
        } else {
            chosen = best.size() >= 2 ? best : all;
        }

        List<GalleryPreviewVO.ImageItemVO> images = new ArrayList<>();
        Map<String, Integer> indexByKey = new LinkedHashMap<>();
        for (ImageCandidate candidate : chosen) {
            String candidateUrl = upgradeImageUrl(candidate.url());
            String key = imageKey(candidateUrl);
            ImageCandidate normalized = new ImageCandidate(candidate.element(), candidateUrl);
            Integer existing = indexByKey.get(key);
            if (existing != null) {
                // 同一张图出现缩略图 + 原图时，保留原图
                GalleryPreviewVO.ImageItemVO old = images.get(existing);
                if (isThumbUrl(old.getUrl()) && !isThumbUrl(candidateUrl)) {
                    fillImage(old, normalized);
                }
                continue;
            }
            if (images.size() >= MAX_IMAGE_PREVIEW) {
                break;
            }
            GalleryPreviewVO.ImageItemVO item = new GalleryPreviewVO.ImageItemVO();
            fillImage(item, normalized);
            indexByKey.put(key, images.size());
            images.add(item);
        }
        return images;
    }

    private void fillImage(GalleryPreviewVO.ImageItemVO item, ImageCandidate candidate) {
        item.setUrl(candidate.url());
        item.setWidth(attrAsInt(candidate.element(), "width"));
        item.setHeight(attrAsInt(candidate.element(), "height"));
        item.setLazy(!candidate.url().equals(candidate.element().attr("src")));
    }

    /** 就近找一个能代表「一张图一个格子」的容器，用于聚类 */
    private Element findImageContainer(Element element) {
        Element current = element;
        for (int depth = 0; depth < 4 && current != null; depth++) {
            Element parent = current.parent();
            if (parent == null || "body".equals(parent.tagName()) || "html".equals(parent.tagName())) {
                return null;
            }
            String tag = parent.tagName();
            boolean container = "li".equals(tag) || "dd".equals(tag) || "figure".equals(tag)
                    || "tr".equals(tag) || ("div".equals(tag) && !parent.className().isBlank());
            if (container) {
                return parent;
            }
            current = parent;
        }
        return null;
    }

    /** 侧栏推荐、评论、页脚等区域里的图片不属于正文 */
    private boolean isInsideContentNoise(Element element) {
        Element current = element;
        for (int depth = 0; depth < 6 && current != null; depth++) {
            String tag = current.tagName();
            if ("nav".equals(tag) || "header".equals(tag) || "footer".equals(tag) || "aside".equals(tag)) {
                return true;
            }
            String marker = current.className() + " " + current.id();
            if (!marker.isBlank() && NOISE_CONTAINER.matcher(marker).find()) {
                return true;
            }
            current = current.parent();
        }
        return false;
    }

    private String imageKey(String url) {
        String path = url.replaceAll("[?#].*$", "").toLowerCase(Locale.ROOT);
        path = path.replaceAll("/(t|s|m|thumb|thumbs|small|mini|preview|medium)/", "/");
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        name = name.replaceAll("-\\d{2,4}x\\d{2,4}(?=\\.[a-z0-9]+$)", "")
                .replaceAll("[_-](thumb|small|mid|medium|large)(?=\\.[a-z0-9]+$)", "");
        return path.substring(0, Math.max(0, slash + 1)) + name;
    }

    private boolean isThumbUrl(String url) {
        String path = url.replaceAll("[?#].*$", "").toLowerCase(Locale.ROOT);
        return path.matches(".*/(t|s|m|thumb|thumbs|small|mini|preview|medium)/.*");
    }

    private record ImageCandidate(Element element, String url) {
    }

    private String findEnlargedImage(Element element, String pageUrl) {
        Element parent = element.parent();
        for (int depth = 0; depth < 2 && parent != null; depth++, parent = parent.parent()) {
            if (!"a".equals(parent.tagName()) || !parent.hasAttr("href")) {
                continue;
            }
            String href = parent.attr("href").trim();
            if (href.isEmpty() || href.startsWith("javascript:") || !IMAGE_EXTENSION.matcher(href).find()) {
                continue;
            }
            return absolutize(pageUrl, href);
        }
        return null;
    }

    private String firstAttribute(Element element) {
        for (String attr : IMAGE_ATTRS) {
            String value = element.attr(attr).trim();
            if (!value.isEmpty() && !"about:blank".equals(value)) {
                return value;
            }
        }
        return null;
    }

    private String firstSrcsetUrl(String srcset) {
        if (srcset == null || srcset.isBlank()) {
            return null;
        }
        String first = srcset.split(",")[0].trim();
        int space = first.indexOf(' ');
        return space > 0 ? first.substring(0, space) : first;
    }

    private boolean isNoiseImage(Element element, String candidate) {
        String lower = candidate.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".svg") || lower.startsWith("javascript:")) {
            return true;
        }
        Integer width = attrAsInt(element, "width");
        Integer height = attrAsInt(element, "height");
        if ((width != null && width < 80) || (height != null && height < 80)) {
            return true;
        }
        return IMAGE_NOISE.matcher(lower).find() || ASSET_HOST_NOISE.matcher(lower).find();
    }

    private String findNextPageUrl(Document doc, String pageUrl) {
        Elements links = doc.select("a[href], link[rel=next]");
        for (Element link : links) {
            String rel = link.attr("rel").toLowerCase(Locale.ROOT);
            String text = link.text().replaceAll("\\s", "");
            boolean matched = rel.contains("next") || NEXT_TEXT.matcher(text).find();
            if (!matched || PREV_TEXT.matcher(text).find()) {
                continue;
            }
            String href = link.attr("href").trim();
            if (href.isEmpty() || href.startsWith("javascript:") || href.startsWith("#")) {
                continue;
            }
            String resolved = absolutize(pageUrl, href);
            if (resolved != null) {
                return resolved;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------
    // 视频解析
    // ------------------------------------------------------------------------------

    private void addVideoSources(VideoPreviewVO vo, Set<String> seen, Document doc, String pageUrl) {
        List<String> candidates = new ArrayList<>();
        for (String meta : List.of("og:video", "og:video:url", "og:video:secure_url",
                "twitter:player:stream")) {
            doc.select("meta[property='" + meta + "'], meta[name='" + meta + "']")
                    .forEach(metaTag -> candidates.add(metaTag.attr("content")));
        }
        doc.select("meta[itemprop=contentUrl]").forEach(metaTag -> candidates.add(metaTag.attr("content")));
        doc.select("video[src]").forEach(video -> candidates.add(video.attr("src")));
        doc.select("video source[src]").forEach(source -> candidates.add(source.attr("src")));
        doc.select("a[href]").forEach(anchor -> {
            String href = anchor.attr("href");
            if (VIDEO_EXTENSION.matcher(href).find()) {
                candidates.add(href);
            }
        });

        for (String candidate : candidates) {
            addSource(vo, seen, pageUrl, candidate, null);
            if (vo.getSources().size() >= MAX_VIDEO_SOURCES) {
                return;
            }
        }
    }

    private void collectScriptSources(VideoPreviewVO vo, Set<String> seen, Document doc, String pageUrl) {
        if (!vo.getSources().isEmpty()) {
            return;
        }
        // 脚本里的地址常写成 JSON 转义形式（https:\/\/cdn\/a.mp4 或 \u002F），先还原再匹配
        String html = doc.html()
                .replace("\\/", "/")
                .replace("\\u002F", "/")
                .replace("\\u002f", "/");
        Matcher matcher = SCRIPT_VIDEO.matcher(html);
        while (matcher.find() && vo.getSources().size() < MAX_VIDEO_SOURCES) {
            addSource(vo, seen, pageUrl, matcher.group(), null);
        }
    }

    private void addSource(VideoPreviewVO vo, Set<String> seen, String pageUrl, String rawUrl, String mimeType) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return;
        }
        String full = absolutize(pageUrl, rawUrl.trim());
        if (full == null || !seen.add(full)) {
            return;
        }
        String type = detectVideoType(full, mimeType);
        boolean downloadable = type.equals("mp4") || type.equals("webm") || type.equals("mov");

        VideoPreviewVO.VideoSourceVO source = new VideoPreviewVO.VideoSourceVO();
        source.setUrl(full);
        source.setType(type);
        source.setDownloadable(downloadable);
        vo.getSources().add(source);
    }

    private void collectEmbeds(VideoPreviewVO vo, Document doc, String pageUrl) {
        for (Element iframe : doc.select("iframe[src]")) {
            String src = iframe.attr("src").trim();
            if (src.isEmpty() || src.startsWith("javascript:")) {
                continue;
            }
            String full = absolutize(pageUrl, src);
            if (full != null && vo.getEmbeds().size() < MAX_EMBEDS) {
                vo.getEmbeds().add(full);
            }
        }
    }

    private String detectVideoType(String url, String mimeType) {
        String lowerMime = mimeType == null ? "" : mimeType.toLowerCase(Locale.ROOT);
        if (lowerMime.contains("mp4")) {
            return "mp4";
        }
        if (lowerMime.contains("webm")) {
            return "webm";
        }
        if (lowerMime.contains("mpegurl") || lowerMime.contains("m3u8")) {
            return "m3u8";
        }
        String lowerUrl = url.toLowerCase(Locale.ROOT);
        for (String type : List.of("mp4", "webm", "mov", "m3u8")) {
            if (lowerUrl.contains("." + type)) {
                return type;
            }
        }
        return "unknown";
    }

    // ------------------------------------------------------------------------------
    // 通用
    // ------------------------------------------------------------------------------

    private String extractTitle(Document doc, String fallback) {
        String ogTitle = cleanTitle(doc.select("meta[property=og:title]").attr("content"));
        if (!ogTitle.isBlank()) {
            return truncate(ogTitle, 120);
        }
        Element h1 = doc.select("h1").first();
        String heading = cleanTitle(h1 == null ? "" : h1.text());
        if (!heading.isBlank()) {
            return truncate(heading, 120);
        }
        String title = cleanTitle(doc.title());
        return title.isBlank() ? fallback : truncate(title, 120);
    }

    /** Next.js 会在文本节点间插入空注释，标题里会残留 <!-- --> 之类的碎片 */
    private String cleanTitle(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.replaceAll("(?s)<!--.*?-->", " ")
                .replaceAll("[\\u0000-\\u001f]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String extractPoster(Document doc, String pageUrl) {
        String poster = doc.select("meta[property=og:image]").attr("content");
        if (poster.isBlank() && doc.select("video[poster]").first() != null) {
            poster = doc.select("video[poster]").first().attr("poster");
        }
        if (poster.isBlank()) {
            return null;
        }
        return absolutize(pageUrl, poster.trim());
    }

    private String absolutize(String baseUrl, String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (raw.startsWith("//")) {
            return "https:" + raw;
        }
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            return raw;
        }
        try {
            return crawler.resolveRelative(baseUrl, raw);
        } catch (BusinessException e) {
            return null;
        }
    }

    private String originOf(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            return uri.getScheme() + "://" + uri.getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Integer attrAsInt(Element element, String attr) {
        String value = element.attr(attr).replace("px", "").trim();
        if (value.isEmpty()) {
            return null;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
