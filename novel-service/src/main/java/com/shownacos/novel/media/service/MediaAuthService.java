package com.shownacos.novel.media.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.novel.media.dto.MediaSessionLoginRequest;
import com.shownacos.novel.media.vo.MediaSessionLoginVO;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 站点登录：用账号密码提交站点自己的登录表单，拿到 Cookie 后保存为登录会话。
 *
 * 适用于传统的表单登录站点；需要滑块 / 图形验证码 / 前端 JS 登录的站点，
 * 请改用「粘贴浏览器 Cookie」的方式（见 {@link MediaSessionService#save}）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaAuthService {

    /** 账号输入框常见 name */
    private static final Pattern USER_FIELD = Pattern.compile(
            "(?i).*(user|account|email|uname|login|phone|mobile|uid).*");
    /** 密码输入框常见 name */
    private static final Pattern PASS_FIELD = Pattern.compile("(?i).*(pass|pwd).*");
    /** 登录失败提示文案 */
    private static final Pattern LOGIN_FAIL = Pattern.compile(
            "(?i)(密码错误|用户名或密码|账号或密码|用户不存在|登录失败|登录名或密码|验证码错误|"
                    + "incorrect|invalid password|wrong password|login failed|invalid credential)");

    private final NovelCrawlerService crawler;
    private final MediaSessionService sessionService;

    /**
     * 账号登录：提交表单 → 记录 Cookie → 保存会话 → 可选验证登录态。
     */
    public MediaSessionLoginVO login(MediaSessionLoginRequest request) {
        String loginUrl = crawler.validateAndNormalize(request.getLoginUrl());
        MediaSessionLoginVO result = new MediaSessionLoginVO();
        result.setHost(hostOf(loginUrl));

        NovelCrawlerService.FetchResult page;
        try {
            page = crawler.fetch(loginUrl);
        } catch (BusinessException e) {
            result.setSuccess(false);
            result.setMessage("无法打开登录页：" + e.getMessage());
            return result;
        }

        Document doc = page.getDocument();
        Element form = findLoginForm(doc);
        String formAction = page.getFinalUrl();
        if (form != null) {
            String action = form.absUrl("action");
            if (!action.isBlank()) {
                formAction = action;
            }
        }

        Map<String, String> fields = new LinkedHashMap<>();
        String usernameField = trimToEmpty(request.getUsernameField());
        String passwordField = trimToEmpty(request.getPasswordField());
        if (form != null) {
            for (Element input : form.select("input[name]")) {
                String type = input.attr("type").toLowerCase(Locale.ROOT);
                String name = input.attr("name").trim();
                String value = input.attr("value");
                if (name.isEmpty()) {
                    continue;
                }
                if ("password".equals(type)) {
                    if (passwordField.isEmpty()) {
                        passwordField = name;
                    }
                } else if ("hidden".equals(type) || "submit".equals(type)) {
                    // 隐藏域一般是 CSRF token / 来源地址，必须原样带上
                    if (!"submit".equals(type) && !value.isBlank()) {
                        fields.put(name, value);
                    }
                } else if ("text".equals(type) || "email".equals(type) || "tel".equals(type) || "".equals(type)) {
                    if (usernameField.isEmpty() && USER_FIELD.matcher(name).matches()) {
                        usernameField = name;
                    }
                }
            }
        }

        if (passwordField.isEmpty()) {
            result.setSuccess(false);
            result.setMessage("没有在登录页找到密码输入框，该站点可能使用前端 JS 登录。"
                    + "请在浏览器登录后复制 Cookie，用「粘贴 Cookie」方式保存登录态");
            return result;
        }
        if (usernameField.isEmpty()) {
            usernameField = passwordField.contains("pass") ? "username" : "user";
        }

        fields.put(usernameField, request.getUsername());
        fields.put(passwordField, request.getPassword());
        if (request.getExtraFields() != null) {
            for (Map.Entry<String, String> entry : request.getExtraFields().entrySet()) {
                if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                    fields.put(entry.getKey(), entry.getValue());
                }
            }
        }

        NovelCrawlerService.FormLoginResult submitted;
        try {
            submitted = crawler.postForm(formAction, fields);
        } catch (BusinessException e) {
            result.setSuccess(false);
            result.setMessage("提交登录表单失败：" + e.getMessage());
            return result;
        }

        Document after = submitted.getDocument();
        String afterText = after == null ? "" : after.text();
        if (LOGIN_FAIL.matcher(afterText).find()) {
            result.setSuccess(false);
            result.setFinalUrl(submitted.getFinalUrl());
            result.setMessage("登录失败：" + failureSnippet(afterText)
                    + "。若站点有图形验证码或滑块验证，请改用「粘贴 Cookie」方式");
            return result;
        }

        // 登录页与表单提交地址可能不同（passport 子域），两边都保存，保证后续页面抓取能带上 Cookie
        Map<String, String> merged = new LinkedHashMap<>();
        Set<String> hosts = new LinkedHashSet<>();
        for (String url : loginTargets(loginUrl, formAction, submitted.getFinalUrl())) {
            Map<String, String> cookies = crawler.cookiesOf(url);
            if (cookies.isEmpty()) {
                continue;
            }
            hosts.add(hostOf(url));
            merged.putAll(cookies);
        }
        if (merged.isEmpty()) {
            result.setSuccess(false);
            result.setFinalUrl(submitted.getFinalUrl());
            result.setMessage("登录请求没有拿到 Cookie，该站点可能依赖前端脚本写入登录态。"
                    + "请在浏览器登录后按 F12 → Network 复制请求头里的 Cookie，用「粘贴 Cookie」方式保存");
            return result;
        }

        String note = "账号登录：" + request.getUsername();
        for (String host : hosts) {
            if (!host.isBlank()) {
                sessionService.saveCookies(host, merged, null, note);
            }
        }
        result.setSuccess(true);
        result.setFinalUrl(submitted.getFinalUrl());
        result.setCookieCount(merged.size());
        result.setMessage("登录成功，已保存 " + hosts.size() + " 个域名的登录态（" + merged.size() + " 项 Cookie）");

        String verifyUrl = trimToEmpty(request.getVerifyUrl());
        if (!verifyUrl.isEmpty()) {
            MediaSessionLoginVO verified = verify(verifyUrl);
            result.setVerified(verified.getVerified());
            result.setVerifyMessage(verified.getMessage());
            result.setPageTitle(verified.getPageTitle());
        }
        log.info("站点账号登录完成：{}，Cookie {} 项", hosts, merged.size());
        return result;
    }

    /**
     * 用已保存的登录态访问目标页面，判断登录是否仍然有效。
     */
    public MediaSessionLoginVO verify(String rawUrl) {
        MediaSessionLoginVO result = new MediaSessionLoginVO();
        String url;
        try {
            url = crawler.validateAndNormalize(rawUrl);
        } catch (BusinessException e) {
            result.setSuccess(false);
            result.setVerified(false);
            result.setMessage(e.getMessage());
            return result;
        }
        result.setHost(hostOf(url));
        try {
            NovelCrawlerService.FetchResult fetched = crawler.fetch(url);
            Document doc = fetched.getDocument();
            result.setFinalUrl(fetched.getFinalUrl());
            result.setPageTitle(doc.title());
            boolean loginPage = findLoginForm(doc) != null;
            result.setSuccess(true);
            result.setVerified(!loginPage);
            result.setMessage(loginPage
                    ? "页面仍是登录表单，登录态可能已过期，或该 Cookie 不属于这个站点"
                    : "已按登录态成功访问该页面，可以正常解析需要登录的资源");
        } catch (BusinessException e) {
            result.setSuccess(false);
            result.setVerified(false);
            result.setMessage("访问失败：" + e.getMessage());
        }
        return result;
    }

    /**
     * 去重后的候选地址（登录页、表单提交地址、跳转后的地址），用于收集 Cookie。
     */
    private Set<String> loginTargets(String... urls) {
        Set<String> targets = new LinkedHashSet<>();
        for (String url : urls) {
            if (url != null && !url.isBlank()) {
                targets.add(url);
            }
        }
        return targets;
    }

    /**
     * 找到含密码输入框的登录表单；部分站点登录框不在 form 里，退回密码框所在容器。
     */
    private Element findLoginForm(Document doc) {
        for (Element form : doc.select("form")) {
            if (form.selectFirst("input[type=password]") != null) {
                return form;
            }
        }
        Element password = doc.selectFirst("input[type=password]");
        return password == null ? null : password.parent();
    }

    /** 从页面文本里截取登录失败提示 */
    private String failureSnippet(String text) {
        String normalized = text.replaceAll("\\s+", " ").trim();
        if (normalized.isEmpty()) {
            return "站点未返回提示";
        }
        java.util.regex.Matcher matcher = LOGIN_FAIL.matcher(normalized);
        if (matcher.find()) {
            int start = Math.max(0, matcher.start() - 10);
            int end = Math.min(normalized.length(), matcher.end() + 30);
            return normalized.substring(start, end);
        }
        return normalized.length() > 60 ? normalized.substring(0, 60) : normalized;
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }
}
