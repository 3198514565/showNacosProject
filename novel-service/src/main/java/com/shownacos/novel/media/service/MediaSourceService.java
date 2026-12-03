package com.shownacos.novel.media.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.dto.MediaAlternativesRequest;
import com.shownacos.novel.media.vo.MediaAlternativesVO;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 换源检索：原站点是登录 / VIP 付费墙时，用作品名去别的地方找同一部作品的公开版本。
 *
 * 说明：只做公开资源检索，不尝试破解任何登录或付费校验。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaSourceService {

    private static final int MAX_TEMPLATES = 5;
    private static final int MAX_ITEMS = 24;
    private static final int MAX_PER_HOST = 2;
    private static final int MAX_TITLE_LENGTH = 60;

    /** 搜索引擎自身域名，不能当作作品来源 */
    private static final Pattern SEARCH_ENGINE_HOST = Pattern.compile(
            "(?i)(bing\\.com|microsoft\\.com|msn\\.com|baidu\\.com|sogou\\.com|so\\.com|"
                    + "google\\.com|duckduckgo\\.com|yandex\\.[a-z]+|w3\\.org|wikipedia\\.org)");

    /** 标题里的站点 / 广告噪音词，清理作品名时去掉 */
    private static final Pattern TITLE_NOISE = Pattern.compile(
            "(?i)(漫画免费|免费漫画|在线漫画|漫画在线|在线阅读|在线看|全集|最新章节|无弹窗|下拉式|"
                    + "comic|manga|manhua)");

    private static final Pattern CHAPTER_TITLE = Pattern.compile(
            "[第【\\[(（]?\\s*\\d+\\s*[话話章卷集回节節期篇][^】\\]）)]*[】\\]）)]?");

    /** 静态资源地址，不是作品页面 */
    private static final Pattern ASSET_URL = Pattern.compile(
            "(?i)\\.(avif|jpe?g|png|gif|webp|svg|ico|css|js|woff2?)(\\?.*)?$");

    /** 只有域名的锚文本，属于页脚 / 广告 */
    private static final Pattern BARE_DOMAIN = Pattern.compile(
            "^[\\w-]+(\\.[\\w-]+)+\\.[a-z]{2,6}(:\\d+)?$", Pattern.CASE_INSENSITIVE);

    private static final Pattern BRACKET = Pattern.compile("[【\\[（(][^】\\]）)]*[】\\]）)]");

    private final NovelCrawlerService crawler;
    private final MediaCrawlerService mediaCrawlerService;

    /**
     * 找到同一部作品的其他公开来源。
     */
    public MediaAlternativesVO findAlternatives(MediaAlternativesRequest request) {
        MediaAlternativesVO vo = new MediaAlternativesVO();
        String keyword = request.getKeyword() == null ? "" : request.getKeyword().trim();
        String sourceUrl = request.getUrl() == null ? "" : request.getUrl().trim();
        vo.setSourceUrl(sourceUrl);

        // 没给作品名时，从原页面标题里提取
        if (keyword.isEmpty()) {
            if (sourceUrl.isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "请填写作品名，或先输入作品页面地址");
            }
            try {
                MediaCrawlerService.WorkSummary summary = mediaCrawlerService.describe(sourceUrl);
                vo.setSourceTitle(summary.title());
                vo.setPaywalled(summary.paywalled());
                keyword = cleanKeyword(summary.title());
            } catch (BusinessException e) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "无法打开原页面，无法自动提取作品名：" + e.getMessage() + "。可在换源输入框里手动填写作品名");
            }
        }
        if (keyword.isEmpty() || keyword.length() < 2) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "没能从页面标题识别出作品名，请在换源输入框里手动填写");
        }
        vo.setKeyword(keyword);

        String excludeHost = hostOf(sourceUrl);
        List<String> templates = request.getTemplates() == null ? List.of() : request.getTemplates();
        Map<String, MediaAlternativesVO.ItemVO> items = new LinkedHashMap<>();
        Map<String, Integer> perHost = new LinkedHashMap<>();

        // 1. 站内搜索模板：精确度最高，优先使用
        boolean templateHit = searchByTemplates(templates, keyword, excludeHost, vo, items, perHost);
        if (!templateHit && !templates.isEmpty()) {
            vo.getWarnings().add("已保存的搜索模板没有匹配到同名作品，已尝试常用站点与搜索引擎");
        }

        // 2. 常用站点：自动发现站点搜索框，命中率通常高于公共搜索引擎
        List<String> sites = request.getSites() == null ? List.of() : request.getSites();
        searchBySites(sites, keyword, excludeHost, vo, items, perHost);

        // 3. 搜索引擎兜底：覆盖面广
        if (items.size() < MAX_ITEMS) {
            List<MediaAlternativesVO.ItemVO> fromSearch = searchEngines(keyword, excludeHost);
            for (MediaAlternativesVO.ItemVO item : fromSearch) {
                if (items.size() >= MAX_ITEMS) {
                    break;
                }
                if (items.containsKey(item.getUrl())) {
                    continue;
                }
                int used = perHost.getOrDefault(item.getHost(), 0);
                if (used >= MAX_PER_HOST) {
                    continue;
                }
                perHost.put(item.getHost(), used + 1);
                items.put(item.getUrl(), item);
            }
        }

        vo.setItems(new ArrayList<>(items.values()));
        if (vo.getItems().isEmpty()) {
            vo.getWarnings().add("没有找到可用的公开来源，可换个更短的作品名再试，或添加自己常用站点的搜索模板");
        }
        return vo;
    }

    /**
     * 常用站点换源：站点没给搜索模板时，抓首页自动发现搜索框再检索。
     */
    private void searchBySites(List<String> sites, String keyword, String excludeHost,
                               MediaAlternativesVO vo, Map<String, MediaAlternativesVO.ItemVO> items,
                               Map<String, Integer> perHost) {
        if (sites == null || sites.isEmpty()) {
            return;
        }
        int used = 0;
        int failed = 0;
        for (String site : sites) {
            if (used >= MAX_TEMPLATES || items.size() >= MAX_ITEMS) {
                return;
            }
            String origin = originOf(site);
            if (origin == null || origin.isBlank()) {
                continue;
            }
            String host = hostOf(origin);
            if (host.isBlank() || host.equals(excludeHost)) {
                continue;
            }
            used++;
            try {
                NovelCrawlerService.SearchResult result = crawler.search(keyword, origin, null, 6);
                for (NovelCrawlerService.SearchItem item : result.getItems()) {
                    if (item.getSourceUrl() == null || item.getSourceUrl().isBlank()
                            || !acceptTitle(item.getTitle(), keyword)) {
                        continue;
                    }
                    String itemHost = hostOf(item.getSourceUrl());
                    if (itemHost.equals(excludeHost)) {
                        continue;
                    }
                    MediaAlternativesVO.ItemVO candidate = new MediaAlternativesVO.ItemVO();
                    candidate.setTitle(truncate(item.getTitle()));
                    candidate.setUrl(item.getSourceUrl());
                    candidate.setHost(itemHost);
                    candidate.setSource("site");
                    candidate.setCover(item.getCoverUrl());
                    if (items.putIfAbsent(candidate.getUrl(), candidate) == null) {
                        perHost.merge(itemHost, 1, Integer::sum);
                    }
                }
            } catch (RuntimeException e) {
                failed++;
                if (failed <= 1) {
                    vo.getWarnings().add("常用站点 " + host + " 自动搜索失败：" + e.getMessage());
                }
                log.debug("常用站点换源失败：{}，原因：{}", origin, e.getMessage());
            }
        }
    }

    /**
     * 用已保存的搜索模板逐个搜索，只保留标题匹配的条目。
     */
    private boolean searchByTemplates(List<String> templates, String keyword, String excludeHost,
                                      MediaAlternativesVO vo, Map<String, MediaAlternativesVO.ItemVO> items,
                                      Map<String, Integer> perHost) {
        if (templates == null || templates.isEmpty()) {
            return false;
        }
        boolean hit = false;
        int used = 0;
        for (String template : templates) {
            if (used >= MAX_TEMPLATES || template == null || template.isBlank()) {
                continue;
            }
            used++;
            String host = hostOf(template.replace("{keyword}", "x"));
            if (host.equals(excludeHost)) {
                // 原站点本身就是会员站，同站搜到的还是付费内容
                continue;
            }
            try {
                NovelCrawlerService.SearchResult result = crawler.search(keyword, null, template, 6);
                for (NovelCrawlerService.SearchItem item : result.getItems()) {
                    if (item.getSourceUrl() == null || item.getSourceUrl().isBlank()) {
                        continue;
                    }
                    if (!acceptTitle(item.getTitle(), keyword)) {
                        continue;
                    }
                    String itemHost = hostOf(item.getSourceUrl());
                    if (itemHost.equals(excludeHost)) {
                        continue;
                    }
                    MediaAlternativesVO.ItemVO candidate = new MediaAlternativesVO.ItemVO();
                    candidate.setTitle(truncate(item.getTitle()));
                    candidate.setUrl(item.getSourceUrl());
                    candidate.setHost(itemHost);
                    candidate.setSource("template");
                    candidate.setCover(item.getCoverUrl());
                    if (items.putIfAbsent(candidate.getUrl(), candidate) == null) {
                        perHost.merge(itemHost, 1, Integer::sum);
                        hit = true;
                    }
                }
            } catch (RuntimeException e) {
                log.debug("换源模板搜索失败：{}，原因：{}", template, e.getMessage());
                vo.getWarnings().add("模板 " + (host.isBlank() ? template : host) + " 搜索失败：" + e.getMessage());
            }
        }
        return hit;
    }

    /**
     * 搜索引擎兜底：依次尝试百度 / 360 / Bing / DuckDuckGo，取结果页里的外部链接。
     */
    private List<MediaAlternativesVO.ItemVO> searchEngines(String keyword, String excludeHost) {
        String query = keyword + " 漫画 在线看";
        List<String> engines = List.of(
                "https://www.baidu.com/s?wd=" + encode(query) + "&rn=20",
                "https://www.so.com/s?q=" + encode(query),
                "https://cn.bing.com/search?q=" + encode(query) + "&count=20&setlang=zh-CN",
                "https://duckduckgo.com/html/?q=" + encode(query));
        for (String engineUrl : engines) {
            try {
                Document doc = crawler.fetch(engineUrl).getDocument();
                List<MediaAlternativesVO.ItemVO> items = parseEngineResults(doc, keyword, excludeHost);
                log.debug("搜索引擎返回：{}，页面 {} 字节，命中 {} 条", engineUrl, doc.html().length(), items.size());
                if (!items.isEmpty()) {
                    return items;
                }
            } catch (RuntimeException e) {
                log.debug("搜索引擎检索失败：{}，原因：{}", engineUrl, e.getMessage());
            }
        }
        return List.of();
    }

    /**
     * 结果页解析：不同引擎的 DOM 结构不同，逐个选择器尝试；
     * 百度 / 360 给的是自家跳转链接，需要还原成真实地址。
     */
    private List<MediaAlternativesVO.ItemVO> parseEngineResults(Document doc, String keyword, String excludeHost) {
        List<MediaAlternativesVO.ItemVO> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (String selector : List.of(
                "#content_left h3 a[href]", "div.result h3 a[href]", ".c-title a[href]",
                "li.res-list h3 a[href]", ".res-title a[href]",
                "li.b_algo h2 a[href]", ".b_algo h2 a[href]",
                "a.result__a[href]", ".result__a[href]")) {
            for (Element anchor : doc.select(selector)) {
                if (items.size() >= MAX_ITEMS) {
                    return items;
                }
                String text = anchor.text().replaceAll("\\s+", " ").trim();
                if (text.length() < 2 || BARE_DOMAIN.matcher(text).matches()) {
                    continue;
                }
                // 页面标题里必须带上作品名，否则多半是无关结果
                if (!acceptTitle(text, keyword)) {
                    continue;
                }
                String url = resolveEngineLink(anchor, excludeHost);
                if (url == null || !seen.add(url)) {
                    continue;
                }
                MediaAlternativesVO.ItemVO item = new MediaAlternativesVO.ItemVO();
                item.setTitle(truncate(text));
                item.setUrl(url);
                item.setHost(hostOf(url));
                item.setSource("search");
                items.add(item);
            }
            if (!items.isEmpty()) {
                return items;
            }
        }
        return items;
    }

    /**
     * 取结果条目的真实地址：普通外链直接用，引擎跳转链接则解析一次跳转。
     */
    private String resolveEngineLink(Element anchor, String excludeHost) {
        String href = anchor.absUrl("href");
        if (href.isBlank() || !href.startsWith("http") || ASSET_URL.matcher(href).find()) {
            return null;
        }
        String host = hostOf(href);
        if (host.isBlank() || host.equals(excludeHost)) {
            return null;
        }
        if (!SEARCH_ENGINE_HOST.matcher(host).find()) {
            return href;
        }
        // baidu.com/link、so.com/link 这类跳转链接，还原成目标站点地址
        String resolved = crawler.resolveRedirect(href);
        if (resolved == null || resolved.isBlank()) {
            return null;
        }
        String targetHost = hostOf(resolved);
        if (targetHost.isBlank() || targetHost.equals(excludeHost) || SEARCH_ENGINE_HOST.matcher(targetHost).find()) {
            return null;
        }
        return resolved;
    }

    /**
     * 从页面标题里提取作品名：去掉站点名、章节号、广告词与括号内容。
     */
    private String cleanKeyword(String rawTitle) {
        String text = rawTitle == null ? "" : rawTitle.trim();
        if (text.isEmpty()) {
            return "";
        }
        // 站点名一般放在分隔符后面：「海贼王 - 某某漫画网」
        String[] parts = text.split("[_|｜\\-–—/]+");
        String core = parts.length > 0 ? parts[0].trim() : text;
        if (core.length() < 2) {
            core = text;
        }
        core = BRACKET.matcher(core).replaceAll(" ");
        core = CHAPTER_TITLE.matcher(core).replaceAll(" ");
        core = TITLE_NOISE.matcher(core).replaceAll(" ");
        core = core.replaceAll("[\\s·•,，.。:：]+", " ").trim();
        return core.length() > 30 ? core.substring(0, 30).trim() : core;
    }

    /** 标题自带付费标记的来源，换过去也还是要钱，直接排除 */
    private static final Pattern PAYWALL_TITLE = Pattern.compile(
            "(?i)(VIP|会员专享|付费|充值|购买|解锁|金币|订阅)");

    /** 标题匹配：去掉标点空白后互相包含即算同一部作品 */
    private boolean titleMatches(String title, String keyword) {
        String normTitle = normalize(title);
        String normKeyword = normalize(keyword);
        if (normTitle.isEmpty() || normKeyword.isEmpty()) {
            return false;
        }
        return normTitle.contains(normKeyword) || normKeyword.contains(normTitle);
    }

    /** 是否是可用候选：标题匹配，且不是付费内容 */
    private boolean acceptTitle(String title, String keyword) {
        return titleMatches(title, keyword) && !PAYWALL_TITLE.matcher(title == null ? "" : title).find();
    }

    private String normalize(String value) {
        return value == null ? "" : value.replaceAll("[\\s\\p{Punct}，。、：；！？（）《》【】「」·]", "").toLowerCase(Locale.ROOT);
    }

    private String truncate(String value) {
        String text = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        return text.length() > MAX_TITLE_LENGTH ? text.substring(0, MAX_TITLE_LENGTH) : text;
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String hostOf(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            String host = URI.create(url.trim()).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** 站点根地址：换源时对首页自动发现搜索框 */
    private String originOf(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(url.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
