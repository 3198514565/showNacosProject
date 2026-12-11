package com.shownacos.novel.media.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.dto.ComicLabTargetRequest;
import com.shownacos.novel.media.vo.ComicLabTargetVO;
import com.shownacos.novel.service.NovelCrawlerService;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 授权漫画靶场白名单：内置固定靶场，自定义配置持久化到媒体库目录。
 */
@Service
public class ComicLabTargetService {

    private static final String DEFAULT_ID = "default";
    private static final String DEFAULT_NAME = "默认授权靶场";
    private static final String DEFAULT_SAMPLE_URL =
            "https://rgrnwmvwhf1.com/h5/pages/comic/comic-detail.html?id=320051";
    private static final String DEFAULT_PAGE_HOST = "rgrnwmvwhf1.com";
    private static final String DEFAULT_PAGE_PATH = "/h5/pages/comic/comic-detail.html";
    private static final String DEFAULT_API_BASE = "https://teaaa.eowtu.cn/jbapi/manhua";
    private static final String DEFAULT_IMAGE_HOST = "cdnr2.bahfn.cn";
    private static final Pattern NUMERIC_ID = Pattern.compile("\\d+");

    private final Path file;
    private final ObjectMapper objectMapper;
    private final NovelCrawlerService crawler;
    private final List<ComicLabTargetVO> customTargets = new ArrayList<>();

    public ComicLabTargetService(MediaLibraryService mediaLibraryService, ObjectMapper objectMapper,
                                 NovelCrawlerService crawler) {
        this.objectMapper = objectMapper;
        this.crawler = crawler;
        Path directory = mediaLibraryService.getRoot().resolve("comic-lab").toAbsolutePath().normalize();
        this.file = directory.resolve("targets.json");
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "创建漫画靶场配置目录失败：" + e.getMessage());
        }
        try {
            customTargets.addAll(readCustomTargets());
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "读取漫画靶场配置失败：" + e.getMessage());
        }
    }

    /**
     * 内置靶场始终排在首位，自定义靶场按创建时间倒序返回。
     */
    public synchronized List<ComicLabTargetVO> list() {
        List<ComicLabTargetVO> result = new ArrayList<>();
        result.add(defaultTarget());
        customTargets.stream()
                .sorted(Comparator.comparing(ComicLabTargetVO::getCreatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .forEach(result::add);
        return result;
    }

    /**
     * 校验授权与所有外部地址后，保存一个自定义靶场。
     */
    public synchronized ComicLabTargetVO add(ComicLabTargetRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.getAuthorizationConfirmed())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "必须确认授权");
        }

        URI sampleUri = normalizeUri(request.getSampleUrl(), "作品示例地址");
        if (!hasNumericId(sampleUri)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "作品示例地址必须包含数字 id 查询参数");
        }
        String pageHost = sampleUri.getHost().toLowerCase(Locale.ROOT);
        String pagePath = sampleUri.getPath();
        String apiBase = normalizeApiBase(request.getApiBase());
        List<String> imageHosts = normalizeImageHosts(request.getImageHosts());

        for (ComicLabTargetVO existing : list()) {
            if (existing.getPageHost() == null || !existing.getPageHost().equalsIgnoreCase(pageHost)) {
                continue;
            }
            if (Boolean.TRUE.equals(existing.getBuiltIn())) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "相同域名的靶场已存在，同一域名只需登记一次");
            }
            if (Boolean.TRUE.equals(existing.getAutoRegistered())) {
                // 自动保存的域名允许用「添加靶场」补全名称、API 与图片 CDN
                String displayName = request.getName() == null ? "" : request.getName().trim();
                existing.setName(displayName.isEmpty() ? pageHost : displayName);
                existing.setSampleUrl(sampleUri.toString());
                existing.setPagePath(pagePath);
                existing.setPagePaths(List.of(pagePath));
                existing.setApiBase(apiBase);
                existing.setImageHosts(imageHosts);
                existing.setAutoRegistered(false);
                writeCustomTargets();
                return existing;
            }
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "相同域名的靶场已存在，同一域名只需登记一次");
        }

        ComicLabTargetVO target = new ComicLabTargetVO();
        target.setId("custom-" + UUID.randomUUID());
        String name = request.getName() == null ? "" : request.getName().trim();
        target.setName(name.isEmpty() ? pageHost : name);
        target.setSampleUrl(sampleUri.toString());
        target.setPageHost(pageHost);
        target.setPagePath(pagePath);
        target.setPagePaths(List.of(pagePath));
        target.setApiBase(apiBase);
        target.setImageHosts(imageHosts);
        target.setBuiltIn(false);
        target.setCreatedAt(System.currentTimeMillis());
        customTargets.add(target);
        writeCustomTargets();
        return target;
    }

    /**
     * 仅允许删除已经保存的自定义靶场，内置靶场不可删除。
     */
    public synchronized void delete(String id) {
        String key = id == null ? "" : id.trim();
        ComicLabTargetVO target = list().stream()
                .filter(item -> Objects.equals(item.getId(), key))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "漫画靶场配置不存在"));
        if (Boolean.TRUE.equals(target.getBuiltIn())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "内置漫画靶场不可删除");
        }
        boolean removed = customTargets.removeIf(item -> Objects.equals(item.getId(), key));
        if (!removed) {
            throw new BusinessException(ResultCode.NOT_FOUND, "漫画靶场配置不存在");
        }
        writeCustomTargets();
    }

    /**
     * 按主机名匹配已登记靶场。http / https、任意端口都可命中，
     * 同一域名只需登记一次，该域名下任意作品页均命中。
     */
    public ComicLabTargetVO match(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getUserInfo() != null) {
            return null;
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return null;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        for (ComicLabTargetVO target : list()) {
            if (target.getPageHost() != null && target.getPageHost().equalsIgnoreCase(host)) {
                return target;
            }
        }
        return null;
    }

    /**
     * 自动登记新域名：解析或内嵌播放遇到未登记的域名时先落盘再返回，
     * 之后可在「靶场设置」里直接复用，不需要事先手动添加。
     */
    public synchronized ComicLabTargetVO autoRegister(String rawUrl) {
        URI uri = normalizeUri(rawUrl, "页面地址");
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        for (ComicLabTargetVO target : list()) {
            if (target.getPageHost() == null || !target.getPageHost().equalsIgnoreCase(host)) {
                continue;
            }
            // 自动保存的域名用最近一次访问的地址刷新示例地址，方便下次一键回填
            if (Boolean.TRUE.equals(target.getAutoRegistered())
                    && !Objects.equals(target.getSampleUrl(), uri.toString())) {
                target.setSampleUrl(uri.toString());
                target.setPagePath(uri.getPath());
                writeCustomTargets();
            }
            return target;
        }

        ComicLabTargetVO target = new ComicLabTargetVO();
        target.setId("auto-" + UUID.randomUUID());
        String displayHost = uri.getPort() == -1 ? host : host + ":" + uri.getPort();
        target.setName(displayHost);
        target.setSampleUrl(uri.toString());
        target.setPageHost(host);
        String path = uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath();
        target.setPagePath(path);
        target.setPagePaths(List.of(path));
        // 不写死内置靶场的 API：解析时按同源 /jbapi/manhua 兜底探测，避免拿到其他站点的数据
        target.setImageHosts(new ArrayList<>(new LinkedHashSet<>(List.of(host, DEFAULT_IMAGE_HOST))));
        target.setBuiltIn(false);
        target.setAutoRegistered(true);
        target.setCreatedAt(System.currentTimeMillis());
        customTargets.add(target);
        writeCustomTargets();
        return target;
    }

    /**
     * 固定内置授权靶场，每次返回独立对象，避免调用方修改内置配置。
     */
    public ComicLabTargetVO defaultTarget() {
        ComicLabTargetVO target = new ComicLabTargetVO();
        target.setId(DEFAULT_ID);
        target.setName(DEFAULT_NAME);
        target.setSampleUrl(DEFAULT_SAMPLE_URL);
        target.setPageHost(DEFAULT_PAGE_HOST);
        target.setPagePath(DEFAULT_PAGE_PATH);
        target.setPagePaths(List.of(DEFAULT_PAGE_PATH, "/h5/pages/ysm/ysm-more.html"));
        target.setApiBase(DEFAULT_API_BASE);
        target.setImageHosts(List.of(DEFAULT_IMAGE_HOST));
        target.setBuiltIn(true);
        return target;
    }

    private String normalizeApiBase(String rawApiBase) {
        String raw = rawApiBase == null || rawApiBase.isBlank() ? DEFAULT_API_BASE : rawApiBase.trim();
        URI uri = normalizeUri(raw, "API 地址");
        if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "API 地址不允许包含查询参数或片段");
        }
        String normalized = uri.toString();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private List<String> normalizeImageHosts(String rawImageHosts) {
        String[] values = rawImageHosts == null || rawImageHosts.isBlank()
                ? new String[]{DEFAULT_IMAGE_HOST}
                : rawImageHosts.split(",", -1);
        Set<String> hosts = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                continue;
            }
            String candidate = value.trim();
            if (!candidate.matches("^[A-Za-z][A-Za-z0-9+.-]*://.*")) {
                candidate = "https://" + candidate;
            }
            URI uri = normalizeUri(candidate, "图片地址");
            if ((uri.getPath() != null && !uri.getPath().isEmpty() && !"/".equals(uri.getPath()))
                    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "图片 CDN 只能填写主机名，不能包含路径或查询参数");
            }
            hosts.add(uri.getHost().toLowerCase(Locale.ROOT));
        }
        if (hosts.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "图片 CDN 主机列表不能为空");
        }
        return new ArrayList<>(hosts);
    }

    private URI normalizeUri(String rawUrl, String label) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, label + "不能为空");
        }
        try {
            URI uri = URI.create(crawler.validateAndNormalize(rawUrl.trim()));
            String scheme = uri.getScheme();
            if ((!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        label + "仅允许不带用户信息的 http / https 地址");
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, label + "格式无效");
        }
    }

    private boolean hasNumericId(URI uri) {
        String query = uri.getRawQuery();
        if (query == null) {
            return false;
        }
        for (String pair : query.split("&")) {
            int separator = pair.indexOf('=');
            String key = decodeQuery(separator >= 0 ? pair.substring(0, separator) : pair);
            if ("id".equals(key)) {
                String value = decodeQuery(separator >= 0 ? pair.substring(separator + 1) : "");
                if (NUMERIC_ID.matcher(value).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    private String decodeQuery(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "作品示例地址查询参数编码无效");
        }
    }

    private List<ComicLabTargetVO> readCustomTargets() throws IOException {
        if (!Files.isRegularFile(file)) {
            return new ArrayList<>();
        }
        String json = Files.readString(file, StandardCharsets.UTF_8);
        if (json.isBlank()) {
            return new ArrayList<>();
        }
        List<ComicLabTargetVO> stored = objectMapper.readValue(json,
                new TypeReference<List<ComicLabTargetVO>>() {
                });
        List<ComicLabTargetVO> result = new ArrayList<>();
        if (stored != null) {
            for (ComicLabTargetVO target : stored) {
                if (target != null) {
                    result.add(target);
                }
            }
        }
        return result;
    }

    /**
     * 先写临时文件再替换，尽量避免进程中断留下不完整的 JSON。
     */
    private void writeCustomTargets() {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), customTargets);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "保存漫画靶场配置失败：" + e.getMessage());
        }
    }
}
