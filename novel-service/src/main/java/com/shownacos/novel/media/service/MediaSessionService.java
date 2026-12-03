package com.shownacos.novel.media.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.vo.MediaSessionVO;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 站点登录会话：保存登录后拿到的 Cookie，抓取页面、下载图片、代理预览时自动带上，
 * 从而支持「必须登录才能看」的漫画 / 图片站点。
 *
 * 会话落盘在媒体库目录下的 sessions.json，重启服务、换浏览器都不用重新登录。
 */
@Slf4j
@Service
public class MediaSessionService {

    private static final String FILE_NAME = "sessions.json";
    private static final int MAX_SESSIONS = 200;
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    /** Set-Cookie 里的属性字段，粘贴整行 Set-Cookie 时要跳过 */
    private static final Set<String> COOKIE_ATTRIBUTES = Set.of(
            "path", "domain", "expires", "max-age", "samesite", "httponly", "secure",
            "priority", "version", "comment", "partitioned");

    /** 公共后缀，不能当作「同站」判断依据，否则会把不同站点的 Cookie 互相带上 */
    private static final Set<String> PUBLIC_SUFFIX = Set.of(
            "com.cn", "net.cn", "org.cn", "gov.cn", "co.uk", "org.uk", "ac.uk",
            "com.au", "net.au", "co.jp", "com.tw", "com.hk", "co.kr", "com.br");

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    private final Map<String, SiteSession> sessions = new ConcurrentHashMap<>();
    private final Path file;
    private final ObjectMapper objectMapper;

    public MediaSessionService(MediaLibraryService mediaLibraryService, ObjectMapper objectMapper) {
        this.file = mediaLibraryService.getRoot().resolve(FILE_NAME);
        this.objectMapper = objectMapper;
        load();
    }

    /**
     * 手动保存 Cookie（浏览器里登录后复制）。
     */
    public MediaSessionVO save(String urlOrHost, String cookie, String userAgent, String note) {
        Map<String, String> parsed = parseCookie(cookie);
        if (parsed.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "Cookie 内容为空或格式不正确，应形如 sessionid=xxx; token=yyy");
        }
        return saveCookies(urlOrHost, parsed, userAgent, note);
    }

    /**
     * 保存一组 Cookie（账号登录成功后自动调用）。
     */
    public MediaSessionVO saveCookies(String urlOrHost, Map<String, String> cookies, String userAgent, String note) {
        if (cookies == null || cookies.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "没有拿到任何 Cookie，无法保存登录态");
        }
        String host = normalizeHost(urlOrHost);
        SiteSession session = new SiteSession();
        session.setHost(host);
        session.setCookie(joinCookie(cookies));
        session.setUserAgent(blankToNull(userAgent));
        session.setNote(blankToNull(note));
        session.setUpdatedAt(System.currentTimeMillis());
        sessions.put(host, session);
        persist();
        log.info("已保存站点登录会话：{}（{} 项 Cookie）", host, cookies.size());
        return toVO(session);
    }

    /**
     * 列出已保存的会话，最近更新的排在前面。
     */
    public List<MediaSessionVO> list() {
        List<SiteSession> all = new ArrayList<>(sessions.values());
        all.sort(Comparator.comparingLong(SiteSession::getUpdatedAt).reversed());
        List<MediaSessionVO> result = new ArrayList<>(all.size());
        for (SiteSession session : all) {
            result.add(toVO(session));
        }
        return result;
    }

    /**
     * 删除某个域名的会话。
     */
    public void remove(String urlOrHost) {
        String host = normalizeHost(urlOrHost);
        if (sessions.remove(host) != null) {
            persist();
            log.info("已删除站点登录会话：{}", host);
        }
    }

    /**
     * 该地址是否已有可用登录态。
     */
    public boolean hasSession(String url) {
        return findSession(hostOf(url)) != null;
    }

    /**
     * 页面抓取用的 Cookie 串，无会话时返回 null。
     */
    public String cookieHeaderForUrl(String url) {
        return cookieHeaderForHost(hostOf(url));
    }

    /**
     * 按域名取 Cookie 串：支持父域（site.com → img.site.com）与同级子域（passport.site.com → www.site.com）。
     */
    public String cookieHeaderForHost(String host) {
        SiteSession session = findSession(host);
        return session == null ? null : session.getCookie();
    }

    /**
     * 下载 / 代理资源时的 Cookie：优先资源所在域名的会话；
     * 没有且 Referer 与资源同站时，用页面域名的会话（图片常放在独立 CDN 域名上）。
     */
    public String cookieForResource(String resourceUrl, String referer) {
        String own = cookieHeaderForUrl(resourceUrl);
        if (own != null) {
            return own;
        }
        if (referer == null || referer.isBlank()) {
            return null;
        }
        String resourceHost = hostOf(resourceUrl);
        String refererHost = hostOf(referer);
        if (resourceHost.isEmpty() || refererHost.isEmpty() || !sameSite(resourceHost, refererHost)) {
            return null;
        }
        return cookieHeaderForUrl(referer);
    }

    /**
     * 该地址应该使用的 UA：登录态常与 UA 绑定，会话里存了 UA 就固定用它。
     */
    public String userAgentForUrl(String url, String defaultUserAgent) {
        SiteSession session = findSession(hostOf(url));
        String userAgent = session == null ? null : session.getUserAgent();
        return userAgent == null || userAgent.isBlank() ? defaultUserAgent : userAgent;
    }

    /**
     * 解析 Cookie 文本：兼容浏览器复制的 "name=value; name2=value2" 与多行 Set-Cookie。
     */
    public static Map<String, String> parseCookie(String raw) {
        Map<String, String> pairs = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return pairs;
        }
        String text = raw.trim();
        if (text.regionMatches(true, 0, "cookie:", 0, 7)) {
            text = text.substring(7);
        }
        for (String line : text.split("[\\r\\n]+")) {
            for (String segment : line.split(";")) {
                String pair = segment.trim();
                if (pair.isEmpty()) {
                    continue;
                }
                int eq = pair.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String name = pair.substring(0, eq).trim();
                String value = pair.substring(eq + 1).trim();
                if (name.isEmpty() || value.isEmpty() || COOKIE_ATTRIBUTES.contains(name.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                pairs.put(name, value);
            }
        }
        return pairs;
    }

    /**
     * 把 Cookie 表单拼回请求头格式。
     */
    public static String joinCookie(Map<String, String> cookies) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : cookies.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append("; ");
            }
            builder.append(entry.getKey()).append('=').append(entry.getValue() == null ? "" : entry.getValue());
        }
        return builder.toString();
    }

    /**
     * 找到匹配的会话：优先精确域名，其次父域，最后同站子域。
     */
    private SiteSession findSession(String host) {
        if (host == null || host.isBlank()) {
            return null;
        }
        SiteSession best = null;
        for (SiteSession session : sessions.values()) {
            String stored = session.getHost();
            if (stored == null || stored.isBlank()) {
                continue;
            }
            boolean matched = stored.equals(host)
                    || host.endsWith("." + stored)
                    || sameSite(stored, host);
            if (!matched) {
                continue;
            }
            // 域名越长越精确，避免宽泛的父域会话覆盖具体子域会话
            if (best == null || stored.length() > best.getHost().length()) {
                best = session;
            }
        }
        return best;
    }

    private boolean sameSite(String a, String b) {
        if (a == null || b == null || a.isBlank() || b.isBlank()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        String domainA = baseDomain(a);
        String domainB = baseDomain(b);
        return domainA != null && domainA.equals(domainB) && !PUBLIC_SUFFIX.contains(domainA);
    }

    private String baseDomain(String host) {
        if (host == null || host.isBlank()) {
            return null;
        }
        if (IPV4.matcher(host).matches() || !host.contains(".")) {
            return host;
        }
        String[] parts = host.split("\\.");
        if (parts.length < 2) {
            return host;
        }
        return parts[parts.length - 2] + "." + parts[parts.length - 1];
    }

    private String hostOf(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /**
     * 允许传地址（取域名）或直接传域名。
     */
    private String normalizeHost(String urlOrHost) {
        String value = urlOrHost == null ? "" : urlOrHost.trim();
        if (value.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请填写站点地址或域名");
        }
        String host = hostOf(value);
        if (host.isEmpty()) {
            // 允许只填域名，例如 example.com 或 www.example.com:8080
            host = value.replaceAll("^[a-zA-Z]+://", "")
                    .replaceAll("/.*$", "")
                    .replaceAll(":\\d+$", "")
                    .trim()
                    .toLowerCase(Locale.ROOT);
        }
        if (host.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "无法识别域名，请填写完整网址，例如 https://www.example.com");
        }
        return host;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private MediaSessionVO toVO(SiteSession session) {
        Map<String, String> cookies = parseCookie(session.getCookie());
        MediaSessionVO vo = new MediaSessionVO();
        vo.setHost(session.getHost());
        vo.setCookieCount(cookies.size());
        vo.setCookiePreview(preview(cookies));
        vo.setCustomUserAgent(session.getUserAgent() != null && !session.getUserAgent().isBlank());
        vo.setNote(session.getNote());
        vo.setUpdatedAt(TIME_FORMAT.format(Instant.ofEpochMilli(session.getUpdatedAt())));
        return vo;
    }

    /** Cookie 摘要：只露出第一项的键名前半部分，避免完整登录凭证回传前端 */
    private String preview(Map<String, String> cookies) {
        if (cookies.isEmpty()) {
            return "";
        }
        Map.Entry<String, String> first = cookies.entrySet().iterator().next();
        String value = first.getValue();
        String masked = value.length() <= 4 ? "****" : value.substring(0, 4) + "****";
        return first.getKey() + "=" + masked + (cookies.size() > 1 ? " 等 " + cookies.size() + " 项" : "");
    }

    // ------------------------------------------------------------------------------
    // 落盘
    // ------------------------------------------------------------------------------

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            if (json == null || json.isBlank()) {
                return;
            }
            List<SiteSession> list = objectMapper.readValue(json, new TypeReference<List<SiteSession>>() {
            });
            if (list == null) {
                return;
            }
            for (SiteSession session : list) {
                if (session.getHost() != null && session.getCookie() != null) {
                    sessions.put(session.getHost(), session);
                }
            }
            log.info("已加载 {} 个站点登录会话", sessions.size());
        } catch (IOException e) {
            // 文件损坏不影响启动，保留原文件供人工排查
            log.warn("读取站点登录会话失败：{}，原因：{}", file, e.getMessage());
        }
    }

    private void persist() {
        // 超出上限时先淘汰最久未更新的会话
        if (sessions.size() > MAX_SESSIONS) {
            List<SiteSession> all = new ArrayList<>(sessions.values());
            all.sort(Comparator.comparingLong(SiteSession::getUpdatedAt));
            for (int i = 0; i < all.size() - MAX_SESSIONS; i++) {
                sessions.remove(all.get(i).getHost());
            }
        }
        try {
            Files.createDirectories(file.getParent());
            String json = objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(new ArrayList<>(sessions.values()));
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // 落盘失败不影响本次使用，内存里仍然有效
            log.warn("保存站点登录会话失败：{}，原因：{}", file, e.getMessage());
        }
    }

    /**
     * 单个站点的登录会话。
     */
    @Data
    public static class SiteSession {

        private String host;

        /** 原始 Cookie 串：name=value; name2=value2 */
        private String cookie;

        /** 与 Cookie 配套的 UA */
        private String userAgent;

        private String note;

        private long updatedAt;
    }
}
