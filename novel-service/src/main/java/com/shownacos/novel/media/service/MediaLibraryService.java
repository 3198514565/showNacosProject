package com.shownacos.novel.media.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.vo.MediaLibraryItemVO;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 已下载媒体库：把图片 / 视频落盘保存，页面可随时回看、再次下载或删除。
 */
@Slf4j
@Service
public class MediaLibraryService {

    private static final Set<String> KINDS = Set.of("image", "video");
    private static final int MAX_ITEMS_PER_KIND = 300;

    private final Path root;
    private final NovelCrawlerService crawler;
    private final ObjectMapper objectMapper;

    public MediaLibraryService(@Value("${novel.media.library-dir:}") String configuredDir,
                               NovelCrawlerService crawler,
                               ObjectMapper objectMapper) {
        this.crawler = crawler;
        this.objectMapper = objectMapper;
        this.root = resolveRoot(configuredDir);
        for (String kind : KINDS) {
            try {
                Files.createDirectories(root.resolve(kind));
            } catch (IOException e) {
                log.warn("创建媒体库目录失败：{}，原因：{}", root.resolve(kind), e.getMessage());
            }
        }
        log.info("媒体库目录：{}", root);
    }

    /**
     * 媒体库根目录，角色库等附加数据也放在这里，统一跟随 novel.media.library-dir 配置
     */
    public Path getRoot() {
        return root;
    }


    /**
     * 修改媒体分类（重命名文件前缀）
     * 例如：把 gen-123.png 改为 科幻小说_gen-123.png
     */
    public void renameCategory(String kind, String oldName, String newCategory) {
        if (newCategory == null || newCategory.isBlank()) return;

        // 清理分类名，去掉非法字符
        String safeCategory = newCategory.trim().replaceAll("[\\\\/:*?\"<>|_]+", "-");

        // 如果已经是这个分类了，就不改
        if (oldName.startsWith(safeCategory + "_")) return;

        // 移除旧的分类前缀（如果有的话）
        String coreName = oldName;
        int firstUnderscore = oldName.indexOf('_');
        if (firstUnderscore > 0 && oldName.substring(firstUnderscore + 1).startsWith("gen-")) {
            coreName = oldName.substring(firstUnderscore + 1);
        }

        String newName = safeCategory + "_" + coreName;

        try {
            Path dir = kindDir(kind);
            Path oldImage = dir.resolve(oldName);
            Path newImage = dir.resolve(newName);

            // 移动图片
            if (Files.exists(oldImage)) {
                Files.move(oldImage, newImage);
            }

            // 移动对应的提示词 txt
            Path oldTxt = dir.resolve(oldName + ".txt");
            Path newTxt = dir.resolve(newName + ".txt");
            if (Files.exists(oldTxt)) {
                Files.move(oldTxt, newTxt);
            }

            // 移动生成参数快照
            Path oldMeta = dir.resolve(oldName + ".meta.json");
            Path newMeta = dir.resolve(newName + ".meta.json");
            if (Files.exists(oldMeta)) {
                Files.move(oldMeta, newMeta);
            }
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "修改分类失败：" + e.getMessage());
        }
    }
    /**
     * 优先使用用户目录，不可写时退回系统临时目录，保证下载仍可在页面回看
     */
    private Path resolveRoot(String configuredDir) {
        if (configuredDir != null && !configuredDir.isBlank()) {
            return Paths.get(configuredDir).toAbsolutePath().normalize();
        }
        Path home = Paths.get(System.getProperty("user.home", "."), "show-nacos-media")
                .toAbsolutePath().normalize();
        if (ensureWritable(home)) {
            // 之前退到临时目录时保存的文件，换回用户目录后一并接管，避免列表看起来"消失"
            migrateFrom(Paths.get(System.getProperty("java.io.tmpdir", "."), "show-nacos-media"), home);
            return home;
        }
        Path fallback = Paths.get(System.getProperty("java.io.tmpdir", "."), "show-nacos-media")
                .toAbsolutePath().normalize();
        log.warn("用户目录不可写，媒体库改用临时目录：{}", fallback);
        return fallback;
    }

    /**
     * 把旧目录里的媒体文件搬到新目录（同名文件跳过）
     */
    private void migrateFrom(Path oldRoot, Path newRoot) {
        if (!Files.isDirectory(oldRoot)) {
            return;
        }
        int moved = 0;
        for (String kind : KINDS) {
            Path from = oldRoot.resolve(kind);
            if (!Files.isDirectory(from)) {
                continue;
            }
            try (Stream<Path> files = Files.list(from)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    Path target = newRoot.resolve(kind).resolve(file.getFileName().toString());
                    if (Files.exists(target)) {
                        continue;
                    }
                    try {
                        Files.createDirectories(target.getParent());
                        Files.copy(file, target);
                        moved++;
                    } catch (IOException e) {
                        log.warn("迁移媒体文件失败：{}，原因：{}", file, e.getMessage());
                    }
                }
            } catch (IOException e) {
                log.debug("读取旧媒体库目录失败：{}", e.getMessage());
            }
        }
        if (moved > 0) {
            log.info("已从临时媒体库迁移 {} 个文件到 {}", moved, newRoot);
        }
    }

    private boolean ensureWritable(Path dir) {
        try {
            Files.createDirectories(dir);
            Path probe = dir.resolve(".probe");
            Files.write(probe, new byte[]{1});
            Files.deleteIfExists(probe);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 由后端抓取资源后落盘，返回库内条目
     */
    public MediaLibraryItemVO saveFromUrl(String url, String referer, String kind) {
        String targetKind = kind == null ? "image" : kind.toLowerCase(Locale.ROOT);
        NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(url, referer == null ? null : referer);
        if (binary == null || binary.getContent() == null || binary.getContent().length == 0) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "资源下载失败，请确认地址可直接访问");
        }
        String filename = filenameOf(url, binary.getContentType(), targetKind);
        String saved = save(targetKind, filename, binary.getContent());
        if (saved == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "写入媒体库失败，请检查磁盘空间");
        }
        MediaLibraryItemVO item = new MediaLibraryItemVO();
        item.setName(saved);
        item.setSize(binary.getContent().length);
        item.setUpdatedAt(System.currentTimeMillis());
        item.setKind(targetKind);
        return item;
    }

    /**
     * 从地址与内容类型推断文件名，缺省补上扩展名
     */
    private String filenameOf(String url, String contentType, String kind) {
        String path = "";
        try {
            path = java.net.URI.create(url).getPath();
        } catch (IllegalArgumentException ignored) {
            // 地址不合法时使用默认文件名
        }
        String name = path == null || path.isBlank() ? "" : path.substring(path.lastIndexOf('/') + 1);
        name = safeName(java.net.URLDecoder.decode(name, java.nio.charset.StandardCharsets.UTF_8));
        if (name.isBlank() || "media".equals(name)) {
            name = kind + "-" + System.currentTimeMillis();
        }
        if (!name.contains(".")) {
            String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
            String ext = type.contains("png") ? ".png"
                    : type.contains("gif") ? ".gif"
                    : type.contains("webp") ? ".webp"
                    : type.contains("mp4") ? ".mp4"
                    : type.contains("webm") ? ".webm"
                    : type.contains("quicktime") ? ".mov"
                    : "video".equals(kind) ? ".mp4" : ".jpg";
            name = name + ext;
        }
        return name;
    }

    /**
     * 保存页面上传的本地文件，返回库内条目
     */
    public MediaLibraryItemVO saveUpload(String kind, String originalName, byte[] content) {
        String targetKind = kind == null ? "image" : kind.toLowerCase(Locale.ROOT);
        if (content == null || content.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "文件内容为空，请重新选择");
        }
        String filename = originalName == null || originalName.isBlank()
                ? targetKind + "-" + System.currentTimeMillis()
                : safeName(originalName);
        String saved = save(targetKind, filename, content);
        if (saved == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "写入媒体库失败，请检查磁盘空间");
        }
        MediaLibraryItemVO item = new MediaLibraryItemVO();
        item.setName(saved);
        item.setSize(content.length);
        item.setUpdatedAt(System.currentTimeMillis());
        item.setKind(targetKind);
        return item;
    }

    /**
     * 保存下载结果，返回库内文件名
     */
    public String save(String kind, String name, byte[] content) {
        if (content == null || content.length == 0) {
            return null;
        }
        Path dir = kindDir(kind);
        String filename = uniqueName(dir, safeName(name));
        try {
            Files.write(dir.resolve(filename), content);
            prune(dir);
            return filename;
        } catch (IOException e) {
            log.warn("写入媒体库失败：{}，原因：{}", filename, e.getMessage());
            return null;
        }
    }

    // 👇 新增一个带 prompt 的保存方法，在生成服务里调用这个
    public String save(String kind, String name, byte[] content, String prompt) {
        String savedName = save(kind, name, content);
        if (savedName != null && prompt != null && !prompt.isBlank()) {
            try {
                Path txtPath = kindDir(kind).resolve(savedName + ".txt");
                Files.writeString(txtPath, prompt);
            } catch (IOException e) {
                log.warn("保存提示词失败", e);
            }
        }
        return savedName;
    }
    // 原来带提示词的保存方法

    // 👇 新增：同时保存正向和负向词
    public String save(String kind, String name, byte[] content, String prompt, String negative) {
        String savedName = save(kind, name, content);
        if (savedName != null) {
            try {
                Path txtPath = kindDir(kind).resolve(savedName + ".txt");
                // 用特殊的分隔符把正向和负向隔开，方便前端解析
                String fullText = "===PROMPT===\n" + (prompt == null ? "" : prompt)
                        + "\n===NEGATIVE===\n" + (negative == null ? "" : negative);
                Files.writeString(txtPath, fullText);
            } catch (IOException e) {
                log.warn("保存提示词失败", e);
            }
        }
        return savedName;
    }

    /**
     * 生成产物落库：图片 / 视频本体 + 提示词 + 生成参数快照。
     * <p>参数快照写到 {@code <文件名>.meta.json}，媒体文件被删除 / 重命名时一并处理，
     * 「再来一张」不依赖前端是否还留着状态。</p>
     */
    public String save(String kind, String name, byte[] content, String prompt, String negative,
                       Map<String, Object> meta) {
        String savedName = save(kind, name, content, prompt, negative);
        if (savedName != null && meta != null && !meta.isEmpty()) {
            writeMeta(kind, savedName, meta);
        }
        return savedName;
    }

    /** 读取某张图的生成参数快照；没有旁路文件时返回空 Map（老数据） */
    public Map<String, Object> meta(String kind, String name) {
        Path path = metaPath(kind, name);
        if (!Files.isRegularFile(path)) {
            return Map.of();
        }
        try {
            Map<?, ?> raw = objectMapper.readValue(Files.readString(path, StandardCharsets.UTF_8), Map.class);
            Map<String, Object> result = new LinkedHashMap<>();
            raw.forEach((key, value) -> result.put(String.valueOf(key), value));
            return result;
        } catch (Exception e) {
            log.warn("读取生成参数失败：{}，原因：{}", path, e.getMessage());
            return Map.of();
        }
    }

    /** 覆盖写入参数快照；失败只记日志，不影响媒体文件本身 */
    private void writeMeta(String kind, String name, Map<String, Object> meta) {
        Path path = metaPath(kind, name);
        try {
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(meta);
            Files.writeString(path, json, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("保存生成参数失败：{}，原因：{}", path, e.getMessage());
        }
    }

    private Path metaPath(String kind, String name) {
        String filename = name == null ? "" : Paths.get(name).getFileName().toString();
        return kindDir(kind).resolve(filename + ".meta.json");
    }
    public List<MediaLibraryItemVO> list(String kind) {
        Path dir = kindDir(kind);
        List<MediaLibraryItemVO> items = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(Files::isRegularFile)
                    .filter(path -> !path.toString().endsWith(".txt"))
                    .filter(path -> !path.toString().endsWith(".meta.json"))
                    .sorted(Comparator.comparingLong((Path path) -> path.toFile().lastModified()).reversed())
                    .limit(MAX_ITEMS_PER_KIND)
                    .forEach(path -> {
                        MediaLibraryItemVO item = new MediaLibraryItemVO();
                        item.setName(path.getFileName().toString());
                        item.setSize(path.toFile().length());
                        item.setUpdatedAt(path.toFile().lastModified());
                        item.setKind(kindOf(path.getFileName().toString()));

                        Path txtPath = dir.resolve(item.getName() + ".txt");
                        if (Files.exists(txtPath)) {
                            try {
                                String content = Files.readString(txtPath);
                                // 👇 解析正负词
                                if (content.contains("===PROMPT===")) {
                                    String[] parts = content.split("===NEGATIVE===");
                                    item.setDescription(parts[0].replace("===PROMPT===\n", "").trim());
                                    if (parts.length > 1) {
                                        item.setNegativeDescription(parts[1].trim());
                                    }
                                } else {
                                    // 兼容旧数据
                                    item.setDescription(content);
                                }
                            } catch (IOException ignored) {}
                        }
                        // 生成参数快照：前端「再来一张」按钮据此判断能否直接复用
                        Path metaPath = dir.resolve(item.getName() + ".meta.json");
                        if (Files.exists(metaPath)) {
                            try {
                                Map<?, ?> raw = objectMapper.readValue(Files.readString(metaPath, StandardCharsets.UTF_8), Map.class);
                                Map<String, Object> params = new LinkedHashMap<>();
                                raw.forEach((key, value) -> params.put(String.valueOf(key), value));
                                item.setParams(params);
                            } catch (Exception ignored) {}
                        }
                        items.add(item);
                    });
        } catch (IOException e) {
            log.warn("读取媒体库失败：{}", e.getMessage());
        }
        return items;
    }

    public Path resolve(String kind, String name) {
        Path dir = kindDir(kind);
        String filename = name == null ? "" : Paths.get(name).getFileName().toString();
        Path path = dir.resolve(filename).normalize();
        if (!path.startsWith(dir) || !Files.isRegularFile(path)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "文件不存在或已被删除");
        }
        return path;
    }

    public void delete(String kind, String name) {
        Path path = resolve(kind, name);
        try {
            String filename = path.getFileName().toString();
            Files.deleteIfExists(path);
            // 👇 连同 txt 与生成参数一起删
            Files.deleteIfExists(kindDir(kind).resolve(filename + ".txt"));
            Files.deleteIfExists(kindDir(kind).resolve(filename + ".meta.json"));
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "删除失败：" + e.getMessage());
        }
    }

    /**
     * 根据扩展名推断内容类型，缺省按二进制处理
     */
    public String contentTypeOf(String filename) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        if (lower.endsWith(".avif")) {
            return "image/avif";
        }
        if (lower.endsWith(".mp4")) {
            return "video/mp4";
        }
        if (lower.endsWith(".webm")) {
            return "video/webm";
        }
        if (lower.endsWith(".mov")) {
            return "video/quicktime";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return "application/octet-stream";
    }

    private Path kindDir(String kind) {
        String normalized = kind == null ? "image" : kind.toLowerCase(Locale.ROOT);
        if (!KINDS.contains(normalized)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的媒体类型：" + kind);
        }
        Path dir = root.resolve(normalized);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "创建媒体库目录失败");
        }
        return dir;
    }

    private String safeName(String name) {
        String value = name == null ? "" : name.trim();
        value = value.replaceAll("[\\\\/:*?\"<>|]+", "_");
        if (value.isBlank()) {
            value = "media";
        }
        return value.length() > 120 ? value.substring(value.length() - 120) : value;
    }

    private String uniqueName(Path dir, String name) {
        String candidate = name;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        int index = 1;
        while (Files.exists(dir.resolve(candidate))) {
            candidate = base + "-" + index++ + ext;
        }
        return candidate;
    }

    private void prune(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> all = files.filter(Files::isRegularFile)
                    .filter(path -> !isSidecar(path.getFileName().toString()))
                    .toList();
            if (all.size() <= MAX_ITEMS_PER_KIND) {
                return;
            }
            all.stream()
                    .sorted(Comparator.comparingLong((Path path) -> path.toFile().lastModified()))
                    .limit(all.size() - MAX_ITEMS_PER_KIND)
                    .forEach(path -> {
                        try {
                            String filename = path.getFileName().toString();
                            Files.deleteIfExists(path);
                            // 旁路文件跟着删，避免留下孤儿
                            Files.deleteIfExists(dir.resolve(filename + ".txt"));
                            Files.deleteIfExists(dir.resolve(filename + ".meta.json"));
                        } catch (IOException ignored) {
                            // 清理失败不影响本次保存
                        }
                    });
        } catch (IOException e) {
            log.debug("媒体库清理失败：{}", e.getMessage());
        }
    }

    /** 提示词 / 参数的旁路文件，不算媒体条目 */
    private boolean isSidecar(String filename) {
        return filename.endsWith(".txt") || filename.endsWith(".meta.json");
    }

    private String kindOf(String filename) {
        String type = contentTypeOf(filename);
        return type.startsWith("video/") ? "video" : "image";
    }
}
