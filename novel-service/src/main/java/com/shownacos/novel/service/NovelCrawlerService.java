package com.shownacos.novel.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.config.NovelCrawlProperties;
import com.shownacos.novel.media.service.MediaSessionService;
import com.shownacos.novel.vo.TocPreviewVO;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用小说页面抓取器：
 * 1. 跟随跳转并按域名做 SSRF 防护；
 * 2. 从目录页识别章节链接（也可用选择器指定）；
 * 3. 从章节页提取正文（常见容器选择器 + 最大文本块兜底）；
 * 4. 清洗广告、导航等噪音行。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NovelCrawlerService {

    private static final int MAX_REDIRECTS = 4;
    private static final int MIN_TOC_LINKS = 3;
    private static final int MAX_CHAPTER_TITLE_LENGTH = 80;
    private static final int MAX_INTRO_LENGTH = 400;

    /** 站内搜索：地址模板中的关键词占位符 */
    private static final String KEYWORD_PLACEHOLDER = "{keyword}";
    private static final int DEFAULT_SEARCH_LIMIT = 20;
    private static final int MAX_SEARCH_LIMIT = 50;
    private static final int MAX_SEARCH_TITLE_LENGTH = 60;
    private static final int MAX_CATEGORIES = 24;
    private static final int DEFAULT_CATEGORY_LIMIT = 60;
    private static final int MAX_CATEGORY_LIMIT = 120;

    /** 常见搜索框输入框名称 */
    private static final Pattern SEARCH_INPUT_NAME = Pattern.compile(
            "q|kw|wd|s|key|keyword|searchkey|searchword|bookname|search|word|name|title|novelname");

    /** 章节标题特征：第 N 章 / Chapter N / 1. 标题 / 序章等 */
    private static final Pattern CHAPTER_TEXT = Pattern.compile(
            "(第\\s*[0-9零一二三四五六七八九十百千万两]{1,12}\\s*[章节回卷集部篇])"
                    + "|((?i:chapter)\\s*\\d{1,5})"
                    + "|(^\\s*\\d{1,5}\\s*[.、:：)）]\\s*\\S)"
                    + "|^(序章|楔子|序言|前言|引子|尾声|后记|终章|番外)");

    /** 导航类文本，不能算作章节 */
    private static final Pattern NOISE_TEXT = Pattern.compile(
            "^(首页|书架|目录|章节目录|全部章节|上一章|下一章|上一页|下一页|尾页|末页|加入书签|返回目录|"
                    + "推荐|登录|注册|排行|排行榜|全部|最新|举报|阅读记录|我的书架|开始阅读|章节列表|手机版|电脑版)$");

    /** 正文中的导航 / 广告噪音行 */
    private static final Pattern NOISE_LINE = Pattern.compile(
            "^(上一章|下一章|返回目录|目录|加入书签|投推荐票|推荐票|月票|打赏|章节报错|手机版|电脑版|返回顶部|"
                    + "本章未完.*|.*请点击下一页.*|.*最快更新.*|.*无弹窗.*|.*首发.*|.*笔趣阁.*)$"
                    + "|(?:https?://|www\\.)");

    /** 章节序号特征：第 12 章 / 第一百二章 / Chapter 12 / 12. 标题 */
    private static final Pattern CN_CHAPTER_NUMBER = Pattern.compile(
            "第\\s*([0-9]{1,6}|[零一二三四五六七八九十百千万两]{1,12})\\s*[章节回]");
    private static final Pattern EN_CHAPTER_NUMBER = Pattern.compile("(?i:chapter)\\s*([0-9]{1,6})");
    private static final Pattern LEADING_CHAPTER_NUMBER = Pattern.compile("^\\s*([0-9]{1,6})\\s*[.、:：\\s]");

    /** 常见正文容器，按优先级排列 */
    private static final String[] CONTENT_SELECTORS = {
            "#content", "#chaptercontent", "#booktxt", "#txtContent", "#htmlContent", "#nr1", "#nr",
            "#chapter-content", ".chapter-content", ".read-content", ".article-content", ".showtxt",
            "#booktext", ".content", "article", "main"
    };

    private static final Set<String> SKIP_TAGS = Set.of(
            "script", "style", "iframe", "noscript", "svg", "button", "input", "select", "textarea", "form");

    private static final Set<String> BLOCK_TAGS = Set.of(
            "p", "div", "li", "tr", "h1", "h2", "h3", "h4", "h5", "h6",
            "section", "article", "td", "blockquote", "pre", "dd", "dt");

    private final NovelCrawlProperties properties;

    /**
     * 站点登录会话（需要登录才能看的站点）。
     * 用 ObjectProvider 延迟获取：媒体库本身依赖本类，直接注入会形成循环依赖。
     */
    private final ObjectProvider<MediaSessionService> sessionProvider;

    /** 浏览器导航请求的常规头，尽量贴近真实浏览器，减少被简单规则拦掉 */
    private static final String ACCEPT_HTML =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8";
    private static final String ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9,en;q=0.8";
    private static final String SEC_CH_UA =
            "\"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\", \"Not-A.Brand\";v=\"99\"";
    /** 被 403 / 429 / 503 拦下时换一个 UA 再试一次 */
    private static final String RETRY_USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";
    private static final int MAX_COOKIE_HOSTS = 500;
    /** 反爬挑战页命中后，依次用搜索引擎爬虫 UA 再取：多数站点为 SEO 放开爬虫 */
    private static final String[] SEARCH_BOT_USER_AGENTS = {
            "Mozilla/5.0 (compatible; Googlebot/2.1; +http://www.google.com/bot.html)",
            "Mozilla/5.0 (compatible; bingbot/2.0; +http://www.bing.com/bingbot.htm)",
            "Mozilla/5.0 (compatible; Baiduspider/2.0; +http://www.baidu.com/search/spider.html)"
    };
    /** EO_Bot / Cloudflare / 阿里云 等挑战页的典型特征 */
    private static final Pattern BOT_CHALLENGE = Pattern.compile(
            "EO_Bot_Ssid|__tst_status|cf-browser-verification|challenge-platform|__jsl|acw_sc__v2|人机验证");

    /** 按域名保存站点下发的 Cookie，模拟浏览器会话，跨请求保持登录 / 验证态 */
    private final Map<String, Map<String, String>> cookieJar = new ConcurrentHashMap<>();

    /**
     * 抓取单个页面，返回文档与最终地址（跟随跳转后）。
     */
    public FetchResult fetch(String rawUrl) {
        String current = normalizeUrl(rawUrl);
        boolean schemeRetried = false;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            validateTarget(current);
            sleepQuietly();
            try {
                Connection.Response response = request(current, null, true, properties.getUserAgent());
                int status = response.statusCode();
                if (status == 403 || status == 429 || status == 503) {
                    // 换移动端 UA 再试一次，部分站点只拦固定指纹
                    sleepQuietly();
                    Connection.Response retry = request(current, null, true, RETRY_USER_AGENT);
                    if (retry.statusCode() < status) {
                        response = retry;
                        status = retry.statusCode();
                    }
                }
                if (status >= 300 && status < 400) {
                    String location = response.header("Location");
                    if (location == null || location.isBlank()) {
                        throw new BusinessException(ResultCode.REMOTE_ERROR, "页面跳转缺少目标地址：" + current);
                    }
                    current = resolveUrl(current, location);
                    continue;
                }
                if (status >= 400) {
                    String hint = status >= 500
                            ? "，目标站点或网络代理暂时不可用，可先在浏览器确认该地址能否打开"
                            : "";
                    throw new BusinessException(ResultCode.REMOTE_ERROR,
                            "页面返回 HTTP " + status + hint + "：" + current);
                }
                String finalUrl = response.url() != null ? response.url().toString() : current;
                Document doc = response.parse();
                // 命中人机验证挑战页时换爬虫 UA 再试，拿到真实页面后继续解析
                if (looksLikeBotChallenge(doc.outerHtml())) {
                    Document botDoc = fetchAsSearchBot(current);
                    if (botDoc != null) {
                        return new FetchResult(botDoc, finalUrl);
                    }
                }
                return new FetchResult(doc, finalUrl);
            } catch (IOException e) {
                // 部分站点只开了 http 或 https 其中一种，连不上时换协议再试一次
                String swapped = schemeRetried ? null : swapScheme(current);
                if (swapped != null) {
                    schemeRetried = true;
                    log.debug("抓取失败，改用 {} 重试：{}", swapped, e.getMessage());
                    current = swapped;
                    continue;
                }
                throw new BusinessException(ResultCode.REMOTE_ERROR,
                        "页面抓取失败：" + describeNetworkError(e, current) + "（" + current + "）");
            }
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR, "页面跳转次数过多，已停止抓取");
    }

    /**
     * 下载二进制资源（图片、视频封面等），可携带 Referer 规避防盗链。
     */
    public BinaryResult fetchBinary(String rawUrl, String referer) {
        String current = normalizeUrl(rawUrl);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            validateTarget(current);
            try {
                Connection.Response response = request(current, referer, false, properties.getUserAgent());
                if (response.statusCode() == 403) {
                    // 部分站点只放行同域 Referer，不带 Referer 被拦时补一次
                    response = request(current, current, false, properties.getUserAgent());
                }
                int status = response.statusCode();
                if (status >= 300 && status < 400) {
                    String location = response.header("Location");
                    if (location == null || location.isBlank()) {
                        throw new BusinessException(ResultCode.REMOTE_ERROR, "资源跳转缺少目标地址：" + current);
                    }
                    current = resolveUrl(current, location);
                    continue;
                }
                if (status >= 400) {
                    throw new BusinessException(ResultCode.REMOTE_ERROR,
                            "资源返回 HTTP " + status + "：" + current);
                }
                return new BinaryResult(response.bodyAsBytes(), response.contentType(), current);
            } catch (IOException e) {
                throw new BusinessException(ResultCode.REMOTE_ERROR,
                        "资源下载失败：" + describeNetworkError(e, current) + "（" + current + "）");
            }
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR, "资源跳转次数过多，已停止下载");
    }

    /**
     * 统一构造请求：补齐浏览器常用头、带上网关 Cookie 与站点登录 Cookie，并记录站点新下发的 Cookie。
     */
    private Connection.Response request(String url, String referer, boolean navigation, String userAgent)
            throws IOException {
        Connection connection = buildConnection(url, referer, navigation, userAgent);
        Connection.Response response = connection.execute();
        storeCookies(hostOf(url), response);
        return response;
    }

    /**
     * 组装请求头与 Cookie：站点登录会话优先于网关 Cookie，保证登录态不被旧 Cookie 覆盖。
     */
    private Connection buildConnection(String url, String referer, boolean navigation, String userAgent) {
        MediaSessionService sessions = sessionProvider.getIfAvailable();
        String effectiveUserAgent = sessions == null
                ? userAgent
                : sessions.userAgentForUrl(url, userAgent);
        Connection connection = Jsoup.connect(url)
                .userAgent(effectiveUserAgent)
                .timeout(properties.getTimeoutMs())
                .maxBodySize(0)
                .followRedirects(false)
                .ignoreHttpErrors(true)
                .ignoreContentType(true)
                .header("Accept-Language", ACCEPT_LANGUAGE)
                .header("Cache-Control", "max-age=0")
                .header("Upgrade-Insecure-Requests", "1")
                .header("sec-ch-ua", SEC_CH_UA)
                .header("sec-ch-ua-mobile", "?0")
                .header("sec-ch-ua-platform", "\"Windows\"");
        if (navigation) {
            connection.header("Accept", ACCEPT_HTML)
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-User", "?1");
        } else {
            connection.header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                    .header("Sec-Fetch-Dest", "image")
                    .header("Sec-Fetch-Mode", "no-cors");
        }
        String host = hostOf(url);
        if (referer != null && !referer.isBlank()) {
            connection.referrer(referer);
            connection.header("Sec-Fetch-Site", host.equals(hostOf(referer)) ? "same-origin" : "cross-site");
        } else {
            connection.header("Sec-Fetch-Site", "none");
        }
        Map<String, String> cookies = new LinkedHashMap<>();
        Map<String, String> stored = cookieJar.get(host);
        if (stored != null && !stored.isEmpty()) {
            cookies.putAll(stored);
        }
        if (sessions != null) {
            String sessionCookie = sessions.cookieHeaderForHost(host);
            if (sessionCookie != null && !sessionCookie.isBlank()) {
                cookies.putAll(MediaSessionService.parseCookie(sessionCookie));
            }
        }
        if (!cookies.isEmpty()) {
            connection.cookies(cookies);
        }
        return connection;
    }

    /**
     * 只解析跳转、不下载正文：把搜索引擎的跳转链接还原成真实地址。
     */
    public String resolveRedirect(String rawUrl) {
        String current = normalizeUrl(rawUrl);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            validateTarget(current);
            java.net.HttpURLConnection connection = null;
            try {
                connection = (java.net.HttpURLConnection) URI.create(current).toURL().openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(Math.min(properties.getTimeoutMs(), 8000));
                connection.setReadTimeout(Math.min(properties.getTimeoutMs(), 8000));
                connection.setRequestProperty("User-Agent", properties.getUserAgent());
                connection.setRequestProperty("Accept", ACCEPT_HTML);
                connection.setRequestMethod("GET");
                int status = connection.getResponseCode();
                String location = connection.getHeaderField("Location");
                if (status >= 300 && status < 400 && location != null && !location.isBlank()) {
                    current = resolveUrl(current, location);
                    continue;
                }
                return current;
            } catch (IOException | IllegalArgumentException e) {
                log.debug("跳转解析失败：{}，原因：{}", current, e.getMessage());
                return null;
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        return null;
    }

    /**
     * 站点当前会话 Cookie（网关记录），账号登录后用来保存登录态。
     */
    public Map<String, String> cookiesOf(String url) {        Map<String, String> stored = cookieJar.get(hostOf(url));
        return stored == null ? new LinkedHashMap<>() : new LinkedHashMap<>(stored);
    }

    /**
     * 提交登录表单：POST 账号密码，记录站点下发的 Cookie，并跟随跳转拿到登录后的页面。
     * 不做自动重试，避免连续错误登录触发风控。
     */
    public FormLoginResult postForm(String rawUrl, Map<String, String> fields) {
        String current = normalizeUrl(rawUrl);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            validateTarget(current);
            sleepQuietly();
            try {
                Connection connection = buildConnection(current, null, true, properties.getUserAgent())
                        .method(Connection.Method.POST);
                if (fields != null) {
                    for (Map.Entry<String, String> entry : fields.entrySet()) {
                        if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                            connection.data(entry.getKey(), entry.getValue());
                        }
                    }
                }
                Connection.Response response = connection.execute();
                String host = hostOf(current);
                storeCookies(host, response);
                int status = response.statusCode();
                if (status >= 300 && status < 400) {
                    String location = response.header("Location");
                    if (location == null || location.isBlank()) {
                        return new FormLoginResult(current, cookiesOf(current), response.parse());
                    }
                    // 登录成功后站点一般跳回首页 / 会员中心，改用 GET 跟随以拿到真实页面
                    FetchResult fetched = fetch(resolveUrl(current, location));
                    return new FormLoginResult(fetched.getFinalUrl(),
                            cookiesOf(fetched.getFinalUrl()), fetched.getDocument());
                }
                String finalUrl = response.url() != null ? response.url().toString() : current;
                return new FormLoginResult(finalUrl, cookiesOf(finalUrl), response.parse());
            } catch (IOException e) {
                throw new BusinessException(ResultCode.REMOTE_ERROR,
                        "登录请求失败：" + describeNetworkError(e, current));
            }
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR, "登录请求跳转次数过多，已停止");
    }

    /** 记住站点下发的 Cookie，后续请求自动带上，模拟同一个浏览器会话 */
    private void storeCookies(String host, Connection.Response response) {
        Map<String, String> received = response.cookies();
        if (host == null || host.isBlank() || received.isEmpty()) {
            return;
        }
        if (cookieJar.size() > MAX_COOKIE_HOSTS && !cookieJar.containsKey(host)) {
            cookieJar.clear();
        }
        cookieJar.computeIfAbsent(host, key -> new ConcurrentHashMap<>()).putAll(received);
    }

    /** 反爬挑战页通常体积很小，避免误判正常页面里的脚本 */
    private boolean looksLikeBotChallenge(String html) {
        return html != null && html.length() < 20000 && BOT_CHALLENGE.matcher(html).find();
    }

    /**
     * 依次尝试各搜索引擎爬虫 UA。部分站点只对真实浏览器做人机验证，却允许爬虫抓取可索引内容。
     * 不自动跟随跳转，保持与主流程一致的 SSRF 防护。
     */
    private Document fetchAsSearchBot(String url) {
        for (String userAgent : SEARCH_BOT_USER_AGENTS) {
            try {
                sleepQuietly();
                Connection.Response response = Jsoup.connect(url)
                        .userAgent(userAgent)
                        .timeout(properties.getTimeoutMs())
                        .maxBodySize(0)
                        .followRedirects(false)
                        .ignoreHttpErrors(true)
                        .ignoreContentType(true)
                        .header("Accept", ACCEPT_HTML)
                        .header("Accept-Language", ACCEPT_LANGUAGE)
                        .execute();
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    Document doc = response.parse();
                    if (!looksLikeBotChallenge(doc.outerHtml())) {
                        return doc;
                    }
                }
            } catch (IOException e) {
                log.debug("爬虫 UA 回退失败：{}，原因：{}", url, e.getMessage());
            }
        }
        return null;
    }

    /**
     * 把网络异常翻译成用户能看懂的提示：域名不存在、连接被重置、超时是最常见的三种。
     * 针对视频站这类"域名经常更换 / 只允许浏览器访问"的站点，附带可操作的建议。
     */
    private String describeNetworkError(IOException e, String url) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = e.getMessage() == null ? "" : e.getMessage();
        String rootMessage = root.getMessage() == null ? "" : root.getMessage();
        String host = hostOf(url);
        if (root instanceof UnknownHostException) {
            return "域名无法解析（" + host + "），该站点域名可能已失效、被 DNS 拦截或按天更换了新域名"
                    + dnsDiagnosis(host)
                    + "；可在浏览器确认页面能打开后，把视频直链（mp4 / m3u8）粘贴解析";
        }
        if (root instanceof SocketTimeoutException) {
            return "请求超时，站点响应过慢或屏蔽了服务端访问；可在浏览器确认能否打开，或直接粘贴视频直链";
        }
        String rootName = root.getClass().getName();
        if (root instanceof javax.net.ssl.SSLException
                || rootName.contains("CertPath")
                || rootMessage.contains("PKIX")
                || rootMessage.toLowerCase(Locale.ROOT).contains("certificate")) {
            return "目标站点证书异常，可能被网络代理拦截或域名未正确解析，服务端无法直接访问";
        }
        if (message.contains("Connection reset") || rootMessage.contains("Connection reset")) {
            return "连接被重置，站点可能屏蔽了服务端访问（反爬 / 网络环境限制）或已失效；"
                    + "可稍后重试，或直接在浏览器复制视频直链后粘贴解析";
        }
        return message.isBlank() ? root.getClass().getSimpleName() : message;
    }

    /** http / https 互换，用于只开了其中一种协议的站点 */
    private String swapScheme(String url) {
        if (url == null) {
            return null;
        }
        if (url.startsWith("https://")) {
            return "http://" + url.substring("https://".length());
        }
        if (url.startsWith("http://")) {
            return "https://" + url.substring("http://".length());
        }
        return null;
    }

    /**
     * 本机 DNS 解析失败时，用公共 DoH 复核一次：能解析说明本机 DNS 被污染 / 拦截，给出可操作建议。
     * 失败不影响主流程，只影响提示文案。
     */
    private String dnsDiagnosis(String host) {
        if (host == null || host.isBlank()) {
            return "";
        }
        try {
            String body = Jsoup.connect("https://dns.alidns.com/resolve?name="
                            + URLEncoder.encode(host, StandardCharsets.UTF_8) + "&type=A")
                    .timeout(4000)
                    .ignoreContentType(true)
                    .execute()
                    .body();
            Matcher matcher = Pattern.compile("\"data\"\\s*:\\s*\"([0-9a-fA-F:.]+)\"").matcher(body);
            if (matcher.find()) {
                return "（公共 DNS 能解析到 " + matcher.group(1) + "，本机 DNS 可能被污染或拦截，可配置 hosts 或换网络后重试）";
            }
            return "（公共 DNS 同样查不到该域名，说明域名确实已失效）";
        } catch (Exception ignored) {
            return "";
        }
    }

    /**
     * 校验并规范化外部地址，供媒体代理等组件复用 SSRF 防护规则。
     */
    public String validateAndNormalize(String rawUrl) {
        String normalized = normalizeUrl(rawUrl);
        validateTarget(normalized);
        return normalized;
    }

    /**
     * 解析相对地址，供媒体组件拼接图片与跳转链接。
     */
    public String resolveRelative(String baseUrl, String location) {
        return resolveUrl(baseUrl, location);
    }

    /**
     * 解析目录：识别书名、作者、简介与章节链接；识别不到目录时按单页正文处理。
     */
    public ParsedToc parseToc(String url, String tocSelector) {
        FetchResult fetched = fetch(url);
        Document doc = fetched.getDocument();

        ParsedToc toc = new ParsedToc();
        toc.setSourceUrl(fetched.getFinalUrl());
        toc.setTitle(extractBookTitle(doc));
        toc.setAuthor(extractAuthor(doc));
        toc.setIntro(extractIntro(doc));

        Elements anchors = findChapterAnchors(doc, tocSelector);
        List<ChapterLink> links = toChapterLinks(anchors, fetched.getFinalUrl());
        if (links.size() >= MIN_TOC_LINKS) {
            normalizeChapterOrder(links);
            toc.setChapters(links);
            return toc;
        }

        // 目录链接过少：可能是单章正文页，或者目录结构无法识别
        String content = extractContent(doc, null);
        if (links.isEmpty() && textLength(content) < 200) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未能识别章节列表与正文，请确认网址是小说目录页，或填写「目录选择器」后重试");
        }
        toc.setSinglePage(true);
        if (!links.isEmpty()) {
            normalizeChapterOrder(links);
            toc.setChapters(links);
            toc.getWarnings().add("仅识别到 " + links.size() + " 个章节链接，已按实际链接导入");
        } else {
            toc.setChapters(List.of(new ChapterLink(extractChapterTitle(doc), fetched.getFinalUrl())));
            toc.getWarnings().add("未识别到目录，已按单页正文导入");
        }
        return toc;
    }

    /**
     * 抓取章节正文，返回已清洗的纯文本（段落以换行分隔）。
     */
    public String fetchChapterContent(String url, String contentSelector) {
        FetchResult fetched = fetch(url);
        return extractContent(fetched.getDocument(), contentSelector);
    }

    public TocPreviewVO toPreview(ParsedToc toc) {
        TocPreviewVO vo = new TocPreviewVO();
        vo.setTitle(toc.getTitle());
        vo.setAuthor(toc.getAuthor());
        vo.setIntro(toc.getIntro());
        vo.setSourceUrl(toc.getSourceUrl());
        vo.setSinglePage(toc.isSinglePage());
        vo.setChapterCount(toc.getChapters().size());
        vo.setSampleTitles(toc.getChapters().stream()
                .limit(20)
                .map(ChapterLink::getTitle)
                .toList());
        vo.setWarnings(toc.getWarnings());
        return vo;
    }

    /**
     * 站内搜索：优先使用搜索地址模板；未提供模板时自动抓取站点首页并识别搜索框。
     */
    public SearchResult search(String keyword, String siteUrl, String searchUrlTemplate, Integer limit) {
        String trimmedKeyword = keyword == null ? "" : keyword.trim();
        if (trimmedKeyword.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "搜索关键词不能为空");
        }
        int max = limit == null || limit <= 0 ? DEFAULT_SEARCH_LIMIT : Math.min(limit, MAX_SEARCH_LIMIT);

        String template = searchUrlTemplate == null ? "" : searchUrlTemplate.trim();
        String searchUrl;
        if (!template.isEmpty()) {
            if (!template.contains(KEYWORD_PLACEHOLDER)) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "搜索地址模板需要包含 " + KEYWORD_PLACEHOLDER + " 占位符，例如 https://site.com/search?keyword="
                                + KEYWORD_PLACEHOLDER);
            }
            searchUrl = normalizeUrl(template.replace(KEYWORD_PLACEHOLDER, encodeKeyword(trimmedKeyword)));
        } else {
            if (siteUrl == null || siteUrl.isBlank()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "请填写站点地址，或使用搜索地址模板");
            }
            searchUrl = discoverSearchUrl(normalizeUrl(siteUrl), trimmedKeyword);
        }

        FetchResult fetched = fetch(searchUrl);
        List<SearchItem> items = parseSearchResults(fetched.getDocument(), fetched.getFinalUrl(), max);
        if (items.isEmpty()) {
            // 部分站点搜索后直接跳转到书籍详情页，这种情况按单本返回
            SearchItem single = singleBookFallback(fetched.getDocument(), fetched.getFinalUrl());
            if (single != null) {
                items.add(single);
            }
        }
        if (items.isEmpty()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "未解析到搜索结果：该站点可能由脚本渲染，或搜索接口有变动，可填写「搜索地址模板」后重试");
        }

        SearchResult result = new SearchResult();
        result.setKeyword(trimmedKeyword);
        result.setSearchUrl(fetched.getFinalUrl());
        result.setSiteName(hostOf(fetched.getFinalUrl()));
        result.setItems(items);
        return result;
    }

    /**
     * 抓取站点首页，找到搜索表单，拼出 GET 搜索地址。
     */
    private String discoverSearchUrl(String siteUrl, String keyword) {
        FetchResult page = fetch(siteUrl);
        Document doc = page.getDocument();

        Element bestForm = null;
        Element bestInput = null;
        int bestScore = -1;
        for (Element form : doc.select("form")) {
            Element input = findTextInput(form);
            if (input == null) {
                continue;
            }
            String action = form.attr("action").toLowerCase();
            String method = form.attr("method").toLowerCase();
            String name = input.attr("name").toLowerCase();
            int score = 1;
            if (SEARCH_INPUT_NAME.matcher(name).matches()) {
                score += 4;
            }
            if (action.contains("search")) {
                score += 3;
            }
            if (method.isEmpty() || "get".equals(method)) {
                score += 2;
            }
            if (score > bestScore) {
                bestScore = score;
                bestForm = form;
                bestInput = input;
            }
        }

        if (bestForm == null || bestInput == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未在该站点找到搜索框，请改用「搜索地址模板」并填写形如 https://site.com/search?keyword="
                            + KEYWORD_PLACEHOLDER + " 的地址");
        }

        String action = bestForm.attr("action");
        String base = action == null || action.isBlank()
                ? page.getFinalUrl()
                : resolveUrl(page.getFinalUrl(), action);
        String separator = base.contains("?") ? "&" : "?";
        return base + separator + bestInput.attr("name") + "=" + encodeKeyword(keyword);
    }

    private Element findTextInput(Element form) {
        for (Element input : form.select("input[name]")) {
            String type = input.attr("type").toLowerCase();
            if (type.isEmpty() || "text".equals(type) || "search".equals(type)) {
                return input;
            }
        }
        return null;
    }

    private String encodeKeyword(String keyword) {
        return URLEncoder.encode(keyword, StandardCharsets.UTF_8).replace("+", "%20");
    }

    // ------------------------------------------------------------------------------
    // 站点分类
    // ------------------------------------------------------------------------------

    /**
     * 抓取站点首页，返回导航里的分类（玄幻、都市、历史等）。
     */
    public List<CategoryLink> listCategories(String siteUrl) {
        FetchResult fetched = fetch(originOf(normalizeUrl(siteUrl)));
        Document doc = fetched.getDocument();
        String host = hostOf(fetched.getFinalUrl());

        List<CategoryLink> categories = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element container : doc.select("nav, [class*=nav], [id*=nav], header, [class*=menu], [id*=menu]")) {
            collectCategories(container, host, categories, seen);
            if (categories.size() >= 3) {
                break;
            }
        }
        if (categories.size() < 3) {
            // 没有语义化导航时，按「短分类链接最集中的父节点」兜底
            categories.clear();
            seen.clear();
            Element cluster = largestCategoryCluster(doc, host);
            if (cluster != null) {
                collectCategories(cluster, host, categories, seen);
            }
        }
        if (categories.size() < MIN_TOC_LINKS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未在该站点导航中识别到分类，可改用「书名搜索」或直接粘贴书籍地址");
        }
        return categories.stream().limit(MAX_CATEGORIES).toList();
    }

    private void collectCategories(Element container, String host, List<CategoryLink> out, Set<String> seen) {
        if (container == null) {
            return;
        }
        for (Element anchor : container.select("a[href]")) {
            if (!isCategoryCandidate(anchor, host)) {
                continue;
            }
            String url = anchor.absUrl("href");
            if (!seen.add(url)) {
                continue;
            }
            out.add(new CategoryLink(anchor.text().replace('\u00A0', ' ').trim(), url));
        }
    }

    private Element largestCategoryCluster(Document doc, String host) {
        Map<Element, Integer> counter = new LinkedHashMap<>();
        for (Element anchor : doc.select("a[href]")) {
            if (!isCategoryCandidate(anchor, host)) {
                continue;
            }
            Element parent = anchor.parent();
            if (parent != null) {
                counter.merge(parent, 1, Integer::sum);
            }
        }
        Element best = null;
        int bestCount = MIN_TOC_LINKS;
        for (Map.Entry<Element, Integer> entry : counter.entrySet()) {
            if (entry.getValue() >= bestCount) {
                bestCount = entry.getValue();
                best = entry.getKey();
            }
        }
        return best;
    }

    /**
     * 分类地址一般是单段纯字母路径（/xh、/ds），章节和书籍地址带数字。
     */
    private boolean isCategoryCandidate(Element anchor, String host) {
        String href = anchor.absUrl("href");
        if (!href.startsWith("http") || href.contains("#") || !host.equals(hostOf(href))) {
            return false;
        }
        String text = anchor.text().replace('\u00A0', ' ').trim();
        if (text.length() < 2 || text.length() > 10 || NOISE_TEXT.matcher(text).matches()) {
            return false;
        }
        String path = pathOf(href);
        if (path.isEmpty() || "/".equals(path) || path.matches(".*\\d.*")) {
            return false;
        }
        return path.split("/").length <= 3;
    }

    /**
     * 分类页书籍列表。
     */
    public CategoryBooks listCategoryBooks(String url, Integer limit) {
        int max = limit == null || limit <= 0 ? DEFAULT_CATEGORY_LIMIT : Math.min(limit, MAX_CATEGORY_LIMIT);
        FetchResult fetched = fetch(url);
        CategoryBooks books = new CategoryBooks();
        books.setCategoryUrl(fetched.getFinalUrl());
        books.setItems(parseSearchResults(fetched.getDocument(), fetched.getFinalUrl(), max));
        books.setNextPageUrl(findNextPageUrl(fetched.getDocument(), fetched.getFinalUrl()));
        return books;
    }

    private String findNextPageUrl(Document doc, String pageUrl) {
        for (Element anchor : doc.select("a[href]")) {
            String text = anchor.text().replace('\u00A0', ' ').trim();
            if (!"下一页".equals(text) && !"下页".equals(text) && !"next".equalsIgnoreCase(text)) {
                continue;
            }
            String url = anchor.absUrl("href");
            if (url.startsWith("http") && !url.equals(pageUrl)) {
                return url;
            }
        }
        return "";
    }

    private String pathOf(String url) {
        try {
            String path = URI.create(url).getPath();
            return path == null ? "" : path;
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private String originOf(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return url;
            }
            int port = uri.getPort();
            return uri.getScheme() + "://" + uri.getHost() + (port > 0 ? ":" + port : "");
        } catch (IllegalArgumentException e) {
            return url;
        }
    }

    /**
     * 解析搜索结果：先定位结果容器，再逐条抽取书名、作者、封面与简介。
     */
    private List<SearchItem> parseSearchResults(Document doc, String pageUrl, int limit) {
        List<SearchItem> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element anchor : pickResultAnchors(doc)) {
            String url = anchor.absUrl("href");
            if (url.isBlank() || url.equals(pageUrl) || !seen.add(url)) {
                continue;
            }
            String title = resultTitle(anchor);
            if (title.isEmpty()) {
                continue;
            }
            Element container = itemContainer(anchor);
            items.add(new SearchItem(title, extractAuthorFrom(container), extractCover(container),
                    extractSnippet(container), url));
            if (items.size() >= limit) {
                break;
            }
        }
        return items;
    }

    private Elements pickResultAnchors(Document doc) {
        List<Element> candidates = new ArrayList<>();
        Map<Element, Integer> score = new LinkedHashMap<>();
        for (Element anchor : doc.select("a[href]")) {
            if (!isSearchCandidate(anchor)) {
                continue;
            }
            candidates.add(anchor);
            Element parent = anchor.parent();
            for (int depth = 0; parent != null && depth < 5; depth++, parent = parent.parent()) {
                if ("body".equals(parent.tagName()) || "html".equals(parent.tagName())) {
                    break;
                }
                score.merge(parent, 1, Integer::sum);
            }
        }
        Element best = null;
        int bestScore = 1;
        for (Map.Entry<Element, Integer> entry : score.entrySet()) {
            if (entry.getValue() > bestScore) {
                bestScore = entry.getValue();
                best = entry.getKey();
            }
        }
        if (best == null) {
            return new Elements(candidates);
        }
        Elements result = new Elements();
        for (Element anchor : best.select("a[href]")) {
            if (isSearchCandidate(anchor)) {
                result.add(anchor);
            }
        }
        return result.isEmpty() ? new Elements(candidates) : result;
    }

    private boolean isSearchCandidate(Element anchor) {
        String href = anchor.absUrl("href");
        if (href.isBlank() || !(href.startsWith("http://") || href.startsWith("https://"))) {
            return false;
        }
        if (isPageChrome(anchor)) {
            return false;
        }
        String title = resultTitle(anchor);
        return !title.isEmpty() && !NOISE_TEXT.matcher(title).matches();
    }

    /**
     * 导航、页头页脚里的链接不是搜索结果。
     */
    private boolean isPageChrome(Element anchor) {
        for (Element parent = anchor.parent(); parent != null; parent = parent.parent()) {
            String tag = parent.tagName();
            if ("nav".equals(tag) || "header".equals(tag) || "footer".equals(tag)) {
                return true;
            }
            if ("body".equals(tag)) {
                return false;
            }
            String marker = (parent.id() + " " + parent.className()).toLowerCase();
            if (marker.contains("nav") || marker.contains("menu") || marker.contains("footer")
                    || marker.contains("header") || marker.contains("breadcrumb") || marker.contains("bread")) {
                return true;
            }
        }
        return false;
    }

    private String resultTitle(Element anchor) {
        String title = anchor.attr("title").replace('\u00A0', ' ').trim();
        if (!title.isEmpty() && title.length() <= MAX_SEARCH_TITLE_LENGTH) {
            return title;
        }
        Element heading = anchor.selectFirst("h1, h2, h3, h4, .book-name, .bookname, .hot_name, .name, .title");
        if (heading != null) {
            String text = heading.text().replace('\u00A0', ' ').trim();
            if (!text.isEmpty() && text.length() <= MAX_SEARCH_TITLE_LENGTH) {
                return text;
            }
        }
        String text = anchor.text().replace('\u00A0', ' ').trim();
        if (text.length() > MAX_SEARCH_TITLE_LENGTH) {
            return "";
        }
        int authorIndex = text.indexOf("作者");
        if (authorIndex > 0) {
            text = text.substring(0, authorIndex).trim();
        }
        return text;
    }

    /**
     * 搜索结果条目容器：向上找带封面或作者信息的最外层，便于抽取作者、简介。
     */
    private Element itemContainer(Element anchor) {
        Element container = anchor;
        for (int depth = 0; depth < 3 && container.parent() != null; depth++) {
            if (container.selectFirst("img, [class*=author]") != null
                    || container.text().contains("作者")) {
                break;
            }
            Element parent = container.parent();
            if ("body".equals(parent.tagName()) || "html".equals(parent.tagName())) {
                break;
            }
            container = parent;
        }
        return container;
    }

    private String extractAuthorFrom(Element container) {
        Element element = container.selectFirst("[class*=author], .book-author, .zuozhe");
        if (element != null) {
            String value = element.text().replaceAll("(?i)^作\\s*者[:：\\s]*", "").trim();
            if (!value.isEmpty()) {
                return truncate(value, 32);
            }
        }
        Matcher matcher = Pattern.compile("作\\s*者[：:\\s]{0,3}([^\\s，,、<|]{1,20})").matcher(container.text());
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private String extractCover(Element container) {
        Element image = container.selectFirst("img");
        if (image == null) {
            return "";
        }
        String url = image.absUrl("data-src");
        return url.isBlank() ? image.absUrl("src") : url;
    }

    private String extractSnippet(Element container) {
        Element element = container.selectFirst(".hot_des, .desc, .intro, .book-intro, .summary, p");
        if (element == null) {
            return "";
        }
        String value = element.text().replace('\u00A0', ' ').trim();
        return truncate(value, 120);
    }

    /**
     * 搜索直接跳转到书籍详情页时，按单本返回。
     */
    private SearchItem singleBookFallback(Document doc, String pageUrl) {
        if (findChapterAnchors(doc, null).size() < MIN_TOC_LINKS) {
            return null;
        }
        String title = extractBookTitle(doc);
        if (title.isBlank()) {
            return null;
        }
        return new SearchItem(title, extractAuthor(doc), null, truncate(extractIntro(doc), 120), pageUrl);
    }

    private String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    // ------------------------------------------------------------------------------
    // 解析辅助
    // ------------------------------------------------------------------------------

    private Elements findChapterAnchors(Document doc, String tocSelector) {
        if (tocSelector != null && !tocSelector.isBlank()) {
            Elements selected = doc.select(tocSelector.trim());
            Elements anchors = new Elements();
            for (Element element : selected) {
                if ("a".equals(element.tagName())) {
                    anchors.add(element);
                } else {
                    anchors.addAll(element.select("a[href]"));
                }
            }
            // 用户显式指定了选择器时，信任其范围，只过滤导航文本与重复链接
            Elements result = new Elements();
            Set<String> seen = new HashSet<>();
            for (Element anchor : anchors) {
                String text = anchor.text().replace('\u00A0', ' ').trim();
                String url = anchor.absUrl("href");
                if (text.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) {
                    continue;
                }
                if (NOISE_TEXT.matcher(text).matches() || !seen.add(url)) {
                    continue;
                }
                result.add(anchor);
            }
            return result;
        }

        Elements byText = findAnchorsByText(doc);
        if (byText.size() >= MIN_TOC_LINKS) {
            return dedupe(byText);
        }
        // 有些站点章节标题没有「第 N 章」，只能按结构识别
        Elements byStructure = findAnchorsByStructure(doc);
        return byStructure.size() > byText.size() ? dedupe(byStructure) : dedupe(byText);
    }

    /**
     * 依据「第 N 章」等标题特征定位目录容器。
     */
    private Elements findAnchorsByText(Document doc) {
        Map<Element, Integer> score = new LinkedHashMap<>();
        for (Element anchor : doc.select("a[href]")) {
            if (!isChapterLink(anchor)) {
                continue;
            }
            Element parent = anchor.parent();
            for (int depth = 0; parent != null && depth < 5; depth++, parent = parent.parent()) {
                // body / html 会把导航、"最新章节"入口和完整目录混在一起，不能作为目录容器
                if ("body".equals(parent.tagName()) || "html".equals(parent.tagName())) {
                    break;
                }
                score.merge(parent, 1, Integer::sum);
            }
        }

        Element best = null;
        int bestScore = 0;
        for (Map.Entry<Element, Integer> entry : score.entrySet()) {
            if (entry.getValue() > bestScore) {
                bestScore = entry.getValue();
                best = entry.getKey();
            }
        }
        if (best == null || bestScore < MIN_TOC_LINKS) {
            return new Elements();
        }

        Elements anchors = new Elements();
        for (Element anchor : best.select("a[href]")) {
            if (isChapterLink(anchor)) {
                anchors.add(anchor);
            }
        }
        return anchors;
    }

    /**
     * 结构兜底：章节标题没有固定格式时，选取「同站点短标题链接最集中」的容器。
     * 目录容器通常带有 list / chapter / catalog 等语义标记，否则要求链接数量足够多。
     */
    private Elements findAnchorsByStructure(Document doc) {
        String pageHost = hostOf(doc.baseUri());
        if (pageHost.isEmpty()) {
            return new Elements();
        }
        Map<Element, Integer> score = new LinkedHashMap<>();
        for (Element anchor : doc.select("a[href]")) {
            if (!isStructuralCandidate(anchor, pageHost, doc)) {
                continue;
            }
            Element parent = anchor.parent();
            for (int depth = 0; parent != null && depth < 5; depth++, parent = parent.parent()) {
                if ("body".equals(parent.tagName()) || "html".equals(parent.tagName())) {
                    break;
                }
                score.merge(parent, 1, Integer::sum);
            }
        }

        Element best = null;
        int bestValue = 0;
        for (Map.Entry<Element, Integer> entry : score.entrySet()) {
            int value = entry.getValue() + (isChapterContainer(entry.getKey()) ? 2 : 0);
            if (value > bestValue) {
                bestValue = value;
                best = entry.getKey();
            }
        }
        if (best == null) {
            return new Elements();
        }

        Elements anchors = new Elements();
        for (Element anchor : best.select("a[href]")) {
            if (isStructuralCandidate(anchor, pageHost, doc)) {
                anchors.add(anchor);
            }
        }
        anchors = filterByCommonPath(anchors);
        if (anchors.size() < MIN_TOC_LINKS) {
            return new Elements();
        }
        // 没有目录语义线索时，少量链接更可能是「最新章节」或推荐位，不做目录
        if (!isChapterContainer(best) && anchors.size() < 10) {
            return new Elements();
        }
        return anchors;
    }

    private boolean isStructuralCandidate(Element anchor, String pageHost, Document doc) {
        String href = anchor.absUrl("href");
        if (href.isBlank() || href.contains("#") || !href.startsWith("http")) {
            return false;
        }
        if (!pageHost.equals(hostOf(href)) || href.equals(doc.baseUri())) {
            return false;
        }
        String text = anchor.text().replace('\u00A0', ' ').trim();
        if (text.isEmpty() || text.length() > 40 || NOISE_TEXT.matcher(text).matches()) {
            return false;
        }
        return !isPageChrome(anchor);
    }

    /**
     * 同一本小说的章节地址通常共享首段路径（如 /50694/1），用它排掉面包屑、分类等杂链接。
     */
    private Elements filterByCommonPath(Elements anchors) {
        Map<String, Integer> counter = new LinkedHashMap<>();
        for (Element anchor : anchors) {
            String key = firstPathSegment(anchor.absUrl("href"));
            if (!key.isEmpty()) {
                counter.merge(key, 1, Integer::sum);
            }
        }
        String bestKey = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> entry : counter.entrySet()) {
            if (entry.getValue() > bestCount) {
                bestCount = entry.getValue();
                bestKey = entry.getKey();
            }
        }
        if (bestKey == null || bestCount < MIN_TOC_LINKS) {
            return anchors;
        }
        Elements result = new Elements();
        for (Element anchor : anchors) {
            if (bestKey.equals(firstPathSegment(anchor.absUrl("href")))) {
                result.add(anchor);
            }
        }
        return result.size() >= MIN_TOC_LINKS ? result : anchors;
    }

    private String firstPathSegment(String url) {
        try {
            String path = URI.create(url).getPath();
            if (path == null) {
                return "";
            }
            for (String part : path.split("/")) {
                if (!part.isBlank()) {
                    return part.toLowerCase();
                }
            }
            return "";
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /**
     * 容器自身或上两级祖先带有 list / chapter / catalog 等目录标记。
     */
    private boolean isChapterContainer(Element element) {
        Element current = element;
        for (int depth = 0; depth < 3 && current != null; depth++, current = current.parent()) {
            String tag = current.tagName();
            if ("body".equals(tag) || "html".equals(tag)) {
                return false;
            }
            String marker = (current.id() + " " + current.className()).toLowerCase();
            if (marker.contains("chapter") || marker.contains("catalog") || marker.contains("mulu")
                    || marker.contains("list") || marker.contains("dir") || marker.contains("book")) {
                return true;
            }
        }
        return false;
    }


    private Elements dedupe(Elements anchors) {
        Elements result = new Elements();
        Set<String> seen = new HashSet<>();
        for (Element anchor : anchors) {
            String url = anchor.absUrl("href");
            if (url.isBlank() || !seen.add(url)) {
                continue;
            }
            result.add(anchor);
        }
        return result;
    }

    private boolean isChapterLink(Element anchor) {
        String text = anchor.text().replace('\u00A0', ' ').trim();
        if (text.isEmpty() || text.length() > MAX_CHAPTER_TITLE_LENGTH) {
            return false;
        }
        if (NOISE_TEXT.matcher(text).matches()) {
            return false;
        }
        if (!CHAPTER_TEXT.matcher(text).find()) {
            return false;
        }
        String href = anchor.absUrl("href");
        return href.startsWith("http://") || href.startsWith("https://");
    }

    private List<ChapterLink> toChapterLinks(Elements anchors, String baseUrl) {
        List<ChapterLink> links = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element anchor : anchors) {
            String url = anchor.absUrl("href");
            if (url.isBlank()) {
                url = resolveUrl(baseUrl, anchor.attr("href"));
            }
            if (url.equals(baseUrl) || !seen.add(url)) {
                continue;
            }
            String title = anchor.text().replace('\u00A0', ' ').trim();
            links.add(new ChapterLink(title, url));
        }
        return links;
    }

    /**
     * 校正章节顺序：
     * 1. 目录按「最新章节 → 第一章」倒序排列时整体反转；
     * 2. 「最新章节」入口混入目录导致章节号乱序时，按章节号稳定升序重排；
     * 3. 分卷重新编号（章节号重复）或标题无法解析序号时，保持页面原始顺序。
     */
    private void normalizeChapterOrder(List<ChapterLink> links) {
        if (links.size() < 3) {
            return;
        }
        List<Integer> numbers = new ArrayList<>(links.size());
        for (ChapterLink link : links) {
            Integer number = parseChapterNumber(link.getTitle());
            if (number == null) {
                return;
            }
            numbers.add(number);
        }
        // 章节号重复通常意味着分卷重新编号，不能简单排序
        if (new HashSet<>(numbers).size() != numbers.size()) {
            return;
        }

        boolean ascending = true;
        boolean descending = true;
        for (int i = 1; i < numbers.size(); i++) {
            if (numbers.get(i) < numbers.get(i - 1)) {
                ascending = false;
            }
            if (numbers.get(i) > numbers.get(i - 1)) {
                descending = false;
            }
        }
        if (ascending) {
            return;
        }
        if (descending) {
            Collections.reverse(links);
            return;
        }
        links.sort(Comparator.comparingInt(link -> {
            Integer number = parseChapterNumber(link.getTitle());
            return number == null ? Integer.MAX_VALUE : number;
        }));
    }

    private Integer parseChapterNumber(String title) {
        if (title == null) {
            return null;
        }
        Matcher chinese = CN_CHAPTER_NUMBER.matcher(title);
        if (chinese.find()) {
            String raw = chinese.group(1);
            if (raw.chars().allMatch(Character::isDigit)) {
                return parseIntSafely(raw);
            }
            int value = parseChineseNumber(raw);
            return value > 0 ? value : null;
        }
        Matcher english = EN_CHAPTER_NUMBER.matcher(title);
        if (english.find()) {
            return parseIntSafely(english.group(1));
        }
        Matcher leading = LEADING_CHAPTER_NUMBER.matcher(title);
        if (leading.find()) {
            return parseIntSafely(leading.group(1));
        }
        return null;
    }

    private Integer parseIntSafely(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 中文数字转阿拉伯数字，支持「一百零二」「两千零一」「十二」等写法。
     */
    private int parseChineseNumber(String text) {
        int total = 0;
        int section = 0;
        int number = 0;
        for (int i = 0; i < text.length(); i++) {
            char current = text.charAt(i);
            int digit = "零一二三四五六七八九".indexOf(current);
            if (current == '两') {
                digit = 2;
            }
            if (digit >= 0) {
                number = digit;
                continue;
            }
            int unit = switch (current) {
                case '十' -> 10;
                case '百' -> 100;
                case '千' -> 1000;
                case '万' -> 10000;
                default -> -1;
            };
            if (unit < 0) {
                return -1;
            }
            if (unit == 10000) {
                section = (section + number) * 10000;
                total += section;
                section = 0;
            } else {
                section += (number == 0 ? 1 : number) * unit;
            }
            number = 0;
        }
        return total + section + number;
    }

    private String extractBookTitle(Document doc) {
        String[] metaSelectors = {
                "meta[property=og:novel:book_name]",
                "meta[property=og:title]",
                "meta[name=title]"
        };
        for (String selector : metaSelectors) {
            Element meta = doc.selectFirst(selector);
            if (meta != null && !meta.attr("content").isBlank()) {
                String title = cleanBookTitle(meta.attr("content"));
                if (!title.isBlank()) {
                    return title;
                }
            }
        }
        Element h1 = doc.selectFirst("h1");
        if (h1 != null && !h1.text().isBlank()) {
            String title = cleanBookTitle(h1.text());
            if (!title.isBlank()) {
                return title;
            }
        }
        return cleanBookTitle(doc.title());
    }

    private String cleanBookTitle(String raw) {
        if (raw == null) {
            return "";
        }
        String title = raw.replace('\u00A0', ' ').trim()
                .replace("《", "")
                .replace("》", "");
        title = title.replaceAll("(?i)(最新章节列表|最新章节|全文阅读|全文免费阅读|无弹窗|免费阅读|在线阅读|txt下载).*$", "");
        String[] parts = title.split("\\s*[_|—–]\\s*|\\s+-\\s+");
        if (parts.length > 0 && !parts[0].isBlank()) {
            title = parts[0];
        }
        return title.trim();
    }

    private String extractAuthor(Document doc) {
        String[] selectors = {
                "meta[property=og:novel:author]",
                ".author",
                ".book-author",
                "#info p:nth-child(2)"
        };
        for (String selector : selectors) {
            Element element = doc.selectFirst(selector);
            if (element == null) {
                continue;
            }
            String value = element.hasAttr("content") ? element.attr("content") : element.text();
            value = value.replaceAll("(?i)^作\\s*者[:：\\s]*", "").trim();
            if (!value.isBlank()) {
                return truncate(value, 64);
            }
        }
        String bodyText = doc.body() == null ? "" : doc.body().text();
        Matcher matcher = Pattern.compile("作\\s*者[：:\\s]{0,3}([^\\s，,、<]{1,20})").matcher(bodyText);
        if (matcher.find()) {
            return matcher.group(1).trim();
        }
        return "";
    }

    private String extractIntro(Document doc) {
        String[] selectors = {
                "meta[property=og:description]",
                "meta[name=description]",
                "#intro",
                ".intro",
                ".book-intro",
                ".summary"
        };
        for (String selector : selectors) {
            Element element = doc.selectFirst(selector);
            if (element == null) {
                continue;
            }
            String value = element.hasAttr("content") ? element.attr("content") : element.text();
            value = value.replace('\u00A0', ' ').trim();
            if (!value.isBlank()) {
                return truncate(value, MAX_INTRO_LENGTH);
            }
        }
        return "";
    }

    private String extractChapterTitle(Document doc) {
        Element h1 = doc.selectFirst("h1");
        if (h1 != null && !h1.text().isBlank()) {
            return truncate(h1.text().trim(), MAX_CHAPTER_TITLE_LENGTH);
        }
        String title = doc.title();
        int separator = title.indexOf('_');
        if (separator > 0) {
            title = title.substring(0, separator);
        }
        return truncate(title.trim(), MAX_CHAPTER_TITLE_LENGTH);
    }

    private String extractContent(Document doc, String contentSelector) {
        Element best = null;
        if (contentSelector != null && !contentSelector.isBlank()) {
            best = doc.selectFirst(contentSelector.trim());
            if (best == null) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "未找到「正文选择器」对应的元素：" + contentSelector);
            }
        } else {
            for (String selector : CONTENT_SELECTORS) {
                Element element = doc.selectFirst(selector);
                if (element != null && textLength(element.text()) >= 100) {
                    best = element;
                    break;
                }
            }
            if (best == null) {
                best = largestTextBlock(doc);
            }
        }
        if (best == null) {
            return "";
        }
        return cleanContent(htmlToText(best));
    }

    /**
     * 兜底策略：在所有块级容器中挑选正文最长、链接占比最低的元素。
     */
    private Element largestTextBlock(Document doc) {
        Element best = null;
        int bestLength = 0;
        for (Element element : doc.select("div, section, article, td")) {
            String marker = (element.id() + " " + element.className()).toLowerCase();
            if (marker.contains("nav") || marker.contains("menu") || marker.contains("footer")
                    || marker.contains("header") || marker.contains("comment") || marker.contains("sidebar")) {
                continue;
            }
            int length = textLength(element.text());
            if (length <= bestLength) {
                continue;
            }
            int linkLength = textLength(element.select("a").text());
            if (length > 0 && linkLength > length * 0.35) {
                continue;
            }
            best = element;
            bestLength = length;
        }
        return best;
    }

    private String htmlToText(Element root) {
        StringBuilder builder = new StringBuilder();
        appendText(root, builder);
        return builder.toString();
    }

    private void appendText(Node node, StringBuilder builder) {
        if (node instanceof TextNode textNode) {
            builder.append(textNode.text());
            return;
        }
        if (!(node instanceof Element element)) {
            return;
        }
        String tag = element.tagName();
        if (SKIP_TAGS.contains(tag)) {
            return;
        }
        if ("br".equals(tag)) {
            builder.append('\n');
            return;
        }
        boolean block = BLOCK_TAGS.contains(tag);
        if (block) {
            builder.append('\n');
        }
        for (Node child : element.childNodes()) {
            appendText(child, builder);
        }
        if (block) {
            builder.append('\n');
        }
    }

    private String cleanContent(String raw) {
        String[] lines = raw.replace('\u00A0', ' ').replace("\r", "").split("\n");
        StringBuilder builder = new StringBuilder();
        String previous = null;
        for (String line : lines) {
            String trimmed = line.replace('\u3000', ' ').trim();
            if (trimmed.isEmpty() || trimmed.equals(previous)) {
                continue;
            }
            if (NOISE_LINE.matcher(trimmed).matches()) {
                continue;
            }
            builder.append(trimmed).append('\n');
            previous = trimmed;
        }
        return builder.toString().trim();
    }

    // ------------------------------------------------------------------------------
    // 网络与安全
    // ------------------------------------------------------------------------------

    private String normalizeUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "页面网址不能为空");
        }
        String url = rawUrl.trim();
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://" + url;
        }
        try {
            URI uri = URI.create(url);
            if (uri.getHost() == null) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "网址格式不正确：" + rawUrl);
            }
            return encodeNonAscii(url);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "网址格式不正确：" + rawUrl);
        }
    }

    private String resolveUrl(String baseUrl, String location) {
        try {
            return encodeNonAscii(URI.create(baseUrl).resolve(location.trim()).toString());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "跳转地址不合法：" + location);
        }
    }

    /**
     * 把地址里的中文等非 ASCII 字符按 UTF-8 百分号编码。
     * HttpURLConnection 只按单字节发送请求行，直接传中文会被站点当成乱码参数。
     */
    private String encodeNonAscii(String url) {
        StringBuilder builder = new StringBuilder(url.length());
        for (int i = 0; i < url.length(); ) {
            int codePoint = url.codePointAt(i);
            int charCount = Character.charCount(codePoint);
            if (codePoint < 0x80 && codePoint != ' ') {
                builder.append((char) codePoint);
            } else {
                byte[] bytes = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
                for (byte b : bytes) {
                    builder.append('%').append(String.format("%02X", b));
                }
            }
            i += charCount;
        }
        return builder.toString();
    }

    /**
     * SSRF 防护：默认拒绝内网、本机、链路本地等地址，本地联调可通过配置放开。
     */
    private void validateTarget(String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "网址格式不正确：" + url);
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "仅支持 http / https 地址");
        }
        if (properties.isAllowPrivate()) {
            return;
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "网址缺少主机名");
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (isInternalAddress(address)) {
                    throw new BusinessException(ResultCode.PARAM_ERROR,
                            "出于安全考虑，禁止抓取内网地址：" + host);
                }
            }
        } catch (IOException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "域名解析失败：" + host);
        }
    }

    private boolean isInternalAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
                || address.isLinkLocalAddress() || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        // IPv6 唯一本地地址 fc00::/7
        return bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
    }

    private void sleepQuietly() {
        if (properties.getRequestIntervalMs() <= 0) {
            return;
        }
        try {
            Thread.sleep(properties.getRequestIntervalMs());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "抓取任务已被中断");
        }
    }

    private int textLength(String text) {
        if (text == null) {
            return 0;
        }
        return text.replaceAll("\\s", "").length();
    }

    private String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    @Data
    @AllArgsConstructor
    public static class FetchResult {

        private Document document;

        private String finalUrl;
    }

    @Data
    @AllArgsConstructor
    public static class BinaryResult {

        private byte[] content;

        private String contentType;

        private String finalUrl;
    }

    /**
     * 表单登录结果：登录后的页面、最终地址与站点下发的 Cookie。
     */
    @Data
    @AllArgsConstructor
    public static class FormLoginResult {

        private String finalUrl;

        private Map<String, String> cookies;

        private Document document;
    }

    @Data
    public static class ParsedToc {

        private String title;

        private String author;

        private String intro;

        private String sourceUrl;

        private boolean singlePage;

        private List<ChapterLink> chapters = new ArrayList<>();

        private List<String> warnings = new ArrayList<>();
    }

    @Data
    @AllArgsConstructor
    public static class ChapterLink {

        private String title;

        private String url;
    }

    @Data
    public static class SearchResult {

        private String keyword;

        private String searchUrl;

        private String siteName;

        private List<SearchItem> items = new ArrayList<>();
    }

    @Data
    @AllArgsConstructor
    public static class SearchItem {

        private String title;

        private String author;

        private String coverUrl;

        private String intro;
        /** 书籍目录页地址 */
        private String sourceUrl;
    }

    @Data
    @AllArgsConstructor
    public static class CategoryLink {

        private String name;

        private String url;
    }

    @Data
    public static class CategoryBooks {

        private String categoryUrl;

        private List<SearchItem> items = new ArrayList<>();

        private String nextPageUrl = "";
    }
}
