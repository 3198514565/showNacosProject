package com.shownacos.novel.media.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.vo.ComicLabBookVO;
import com.shownacos.novel.media.vo.ComicLabLibraryPageVO;
import com.shownacos.novel.media.vo.ComicLabMovieVO;
import com.shownacos.novel.media.vo.ComicLabWorkVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 授权靶场漫画库：按作品归档章节，清单与图片文件名共同保证在线阅读顺序。
 */
@Slf4j
@Service
public class ComicLabLibraryService {

    private static final String MANIFEST = "manifest.json";
    /** 视频封面单独存为 000.jpg，不参与章节阅读顺序 */
    private static final String MEDIA_COVER = "000.jpg";
    private static final Pattern IMAGE_NAME = Pattern.compile("\\d+\\.(?:jpg|jpeg|png|gif|webp)");
    private static final Pattern MEDIA_NAME = Pattern.compile("\\d+\\.(?:jpg|jpeg|png|gif|webp|ts|mp4|txt)");
    private static final Pattern ZIP_ENTRY = Pattern.compile(
            "chapter-(\\d+)/(\\d+\\.(?:jpg|jpeg|png|gif|webp|ts|mp4|txt))");

    /** 本机兜底的 ffmpeg 安装位置：配置项与 PATH 都找不到时才用它。 */
    private static final String[] FFMPEG_CANDIDATES = {
            "D:\\WeGameApps\\英雄联盟\\Cross\\icreate\\recorder-release\\ffmpeg.exe",
            "C:\\ffmpeg\\bin\\ffmpeg.exe",
    };

    private final Path root;
    private final ObjectMapper objectMapper;
    private final String ffmpeg;

    public ComicLabLibraryService(MediaLibraryService mediaLibraryService, ObjectMapper objectMapper,
                                  @Value("${novel.media.ffmpeg:}") String configuredFfmpeg) {
        this.objectMapper = objectMapper;
        this.root = mediaLibraryService.getRoot().resolve("comic-lab").toAbsolutePath().normalize();
        this.ffmpeg = resolveFfmpeg(configuredFfmpeg);
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("创建漫画库目录失败：" + root, e);
        }
        log.info("授权靶场漫画库目录：{}", root);
        log.info("视频转封装 ffmpeg：{}", ffmpeg);
    }

    /**
     * ZIP 完整生成后再入库。新书创建一本目录，已有作品只合并或替换本次章节。
     */
    public synchronized void saveDownload(ComicLabWorkVO catalog, Path archive) {
        long workId = catalog.getWorkId();
        String targetId = catalog.getTargetId();
        Path workDir = workDir(targetId, workId);
        Path staging = workDir.resolve(".download-" + UUID.randomUUID());
        Map<Long, List<String>> downloaded = new LinkedHashMap<>();
        Map<Long, ComicLabWorkVO.Chapter> sourceChapters = new HashMap<>();
        catalog.getChapters().forEach(chapter -> sourceChapters.put(chapter.getId(), chapter));

        try {
            Files.createDirectories(staging);
            extractArchive(archive, staging, sourceChapters, downloaded);
            if (downloaded.isEmpty()) {
                throw new BusinessException(ResultCode.SYSTEM_ERROR, "下载文件中没有可入库的图片");
            }

            ComicLabBookVO book = readManifest(workDir);
            if (book == null) {
                book = new ComicLabBookVO();
                book.setWorkId(workId);
            }
            book.setTargetId(targetId);
            book.setTitle(catalog.getTitle());
            book.setPageUrl(catalog.getPageUrl());

            Map<Long, ComicLabBookVO.Chapter> merged = new LinkedHashMap<>();
            book.getChapters().forEach(chapter -> merged.put(chapter.getId(), chapter));
            for (Map.Entry<Long, List<String>> entry : downloaded.entrySet()) {
                long chapterId = entry.getKey();
                replaceChapter(staging, workDir, chapterId);
                ComicLabWorkVO.Chapter source = sourceChapters.get(chapterId);
                ComicLabBookVO.Chapter chapter = new ComicLabBookVO.Chapter();
                chapter.setId(chapterId);
                chapter.setTitle(source.getTitle());
                chapter.setSort(source.getSort());
                chapter.setType(source.getType());
                chapter.setPrice(source.getPrice());
                chapter.setVip(source.getVip());
                entry.getValue().sort(Comparator.comparingInt(this::imageIndex));
                chapter.setImages(entry.getValue());
                chapter.setImageCount(entry.getValue().size());
                merged.put(chapterId, chapter);
            }

            List<ComicLabBookVO.Chapter> chapters = new ArrayList<>(merged.values());
            chapters.sort(chapterComparator(catalog));
            book.setChapters(chapters);
            book.setChapterCount(chapters.size());
            book.setImageCount(chapters.stream().mapToInt(chapter -> chapter.getImageCount()).sum());
            book.setUpdatedAt(System.currentTimeMillis());
            writeManifest(workDir, book);
            log.info("漫画已入库：targetId={}，workId={}，章节={}，图片={}",
                    targetId, workId, book.getChapterCount(), book.getImageCount());
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "漫画入库失败：" + e.getMessage());
        } finally {
            deleteRecursively(staging);
        }
    }

    /**
     * 视频下载完成后入库：整段视频作为单章节保存，并写入封面，供漫画库在线播放。
     */
    public synchronized Path saveMovie(ComicLabMovieVO movie, Path tsFile, byte[] cover) {
        long workId = movie.getMovieId();
        Path workDir = workDir(movie.getTargetId(), workId);
        Path chapterDir = workDir.resolve("chapter-" + workId);
        try {
            Files.createDirectories(chapterDir);
            Path target = chapterDir.resolve("001.ts");
            moveFile(tsFile, target);
            if (cover != null && cover.length > 0) {
                Files.write(chapterDir.resolve(MEDIA_COVER), cover);
            }

            // 顺手转封装出 MP4：MP4 有关键帧索引，浏览器原生播放器才能拖动进度条；
            // 转封装失败不影响入库，阅读器会回退到 TS + mpegts.js 播放。
            Path mp4 = ensureMp4(target);

            ComicLabBookVO.Chapter chapter = new ComicLabBookVO.Chapter();
            chapter.setId(workId);
            chapter.setTitle(movie.getDuration() == null || movie.getDuration().isBlank()
                    ? "完整视频" : "完整视频 · " + movie.getDuration());
            chapter.setSort(0);
            chapter.setType(2);
            chapter.setPrice(0);
            chapter.setVip(false);
            chapter.setImages(List.of(mp4 == null ? "001.ts" : "001.mp4"));
            chapter.setImageCount(1);

            ComicLabBookVO book = new ComicLabBookVO();
            book.setTargetId(movie.getTargetId());
            book.setWorkId(workId);
            book.setTitle(movie.getTitle());
            book.setPageUrl(movie.getPageUrl());
            book.setChapters(List.of(chapter));
            book.setChapterCount(1);
            book.setImageCount(1);
            book.setUpdatedAt(System.currentTimeMillis());
            writeManifest(workDir, book);
            log.info("视频已入库：targetId={}，workId={}，文件={}", movie.getTargetId(), workId, target);
            return target;
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "视频入库失败：" + e.getMessage());
        }
    }

    /**
     * 查找已入库的视频文件，未入库时返回 null。
     */
    public synchronized Path findMovieFile(String targetId, long workId) {
        Path file = workDir(targetId, workId).resolve("chapter-" + workId).resolve("001.ts");
        return Files.isRegularFile(file) ? file : null;
    }

    /** ffmpeg 路径：优先取配置 novel.media.ffmpeg，其次已知安装位置，最后按 PATH 解析。 */
    private static String resolveFfmpeg(String configured) {
        if (configured != null && !configured.isBlank()) {
            return configured.trim();
        }
        for (String candidate : FFMPEG_CANDIDATES) {
            if (Files.isRegularFile(Path.of(candidate))) {
                return candidate;
            }
        }
        return "ffmpeg";
    }

    /** 清单里既可能是老的 TS，也可能是转封装后的 MP4，两者都算视频章节。 */
    private static boolean isVideoFilename(String filename) {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        return name.endsWith(".ts") || name.endsWith(".mp4");
    }

    /**
     * 把 TS 转封装成 MP4（只改封装、不重编码）。MP4 自带关键帧索引，浏览器原生播放器才能自由拖动进度条；
     * 裸 TS 没有索引，mpegts.js 只能按顺序播放已缓冲的区间，进度条只能拖到缓冲末尾。
     * 返回 null 表示转封装失败，调用方回退 TS 播放。
     */
    private Path ensureMp4(Path tsFile) {
        if (ffmpeg == null || !Files.isRegularFile(tsFile)) {
            return null;
        }
        Path mp4 = tsFile.resolveSibling(tsFile.getFileName().toString().replaceAll("(?i)\\.ts$", ".mp4"));
        Path temp = tsFile.resolveSibling("." + UUID.randomUUID() + ".mp4");
        Path logFile = tsFile.resolveSibling("." + UUID.randomUUID() + ".log");
        try {
            // TS 被重新下载过（时间戳比 MP4 新）时需要重新转封装，避免播到旧版本
            if (Files.isRegularFile(mp4) && Files.size(mp4) > 0
                    && Files.getLastModifiedTime(mp4).compareTo(Files.getLastModifiedTime(tsFile)) >= 0) {
                return mp4;
            }
            Process process = new ProcessBuilder(ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
                    "-i", tsFile.toString(), "-c", "copy", "-f", "mp4",
                    "-movflags", "+faststart", temp.toString())
                    .redirectErrorStream(true)
                    .redirectOutput(logFile.toFile())
                    .start();
            if (!process.waitFor(10, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                log.warn("视频转封装超时，回退 TS 播放：{}", tsFile);
                return null;
            }
            if (process.exitValue() != 0 || !Files.isRegularFile(temp) || Files.size(temp) == 0) {
                log.warn("视频转封装失败，回退 TS 播放：{}，原因：{}", tsFile, readTail(logFile));
                return null;
            }
            moveFile(temp, mp4);
            log.info("视频已转封装为 MP4：{}（{} MB）", mp4, Files.size(mp4) / (1024 * 1024));
            return mp4;
        } catch (IOException e) {
            log.warn("视频转封装失败，回退 TS 播放：{}，原因：{}", tsFile, e.getMessage());
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("视频转封装被中断，回退 TS 播放：{}", tsFile);
            return null;
        } finally {
            deleteQuietly(temp);
            deleteQuietly(logFile);
        }
    }

    /** 章节内仍是 TS 的分段逐个转封装；一个都没变时返回原列表引用，避免无谓地重写清单。 */
    private List<String> ensureMp4Chapter(Path chapterDir, List<String> images) {
        List<String> resolved = new ArrayList<>(images);
        boolean changed = false;
        for (int i = 0; i < resolved.size(); i++) {
            if (!resolved.get(i).toLowerCase(Locale.ROOT).endsWith(".ts")) {
                continue;
            }
            Path mp4 = ensureMp4(chapterDir.resolve(resolved.get(i)));
            if (mp4 != null) {
                resolved.set(i, mp4.getFileName().toString());
                changed = true;
            }
        }
        return changed ? resolved : images;
    }

    private String readTail(Path file) {
        try {
            String text = Files.readString(file, StandardCharsets.UTF_8).trim();
            return text.length() > 1000 ? text.substring(text.length() - 1000) : text;
        } catch (IOException e) {
            return e.getMessage();
        }
    }

    private void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("清理转封装临时文件失败：{}，原因：{}", path, e.getMessage());
        }
    }

    /** 系统临时目录与媒体库可能不在同一磁盘，移动失败时退化为复制。 */
    private void moveFile(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(source);
        }
    }

    public synchronized ComicLabLibraryPageVO list(int requestedPage, int requestedSize) {
        int size = Math.max(1, Math.min(requestedSize, 12));
        List<ComicLabBookVO> books = new ArrayList<>();
        if (Files.isDirectory(root)) {
            try (Stream<Path> paths = Files.walk(root, 3)) {
                for (Path manifest : paths.filter(Files::isRegularFile)
                        .filter(path -> MANIFEST.equals(path.getFileName().toString())).toList()) {
                    try {
                        ComicLabBookVO book = readManifest(manifest.getParent());
                        if (book != null) {
                            books.add(book);
                        }
                    } catch (IOException e) {
                        log.warn("忽略损坏的漫画清单：{}，原因：{}", manifest, e.getMessage());
                    }
                }
            } catch (IOException e) {
                throw new BusinessException(ResultCode.SYSTEM_ERROR, "读取漫画库失败：" + e.getMessage());
            }
        }
        books.sort(Comparator.comparing(ComicLabBookVO::getUpdatedAt,
                Comparator.nullsLast(Comparator.reverseOrder())));

        int total = books.size();
        int totalPages = Math.max(1, (total + size - 1) / size);
        int page = Math.max(1, Math.min(requestedPage, totalPages));
        int from = Math.min((page - 1) * size, total);
        int to = Math.min(from + size, total);

        ComicLabLibraryPageVO result = new ComicLabLibraryPageVO();
        result.setPage(page);
        result.setSize(size);
        result.setTotal(total);
        result.setTotalPages(totalPages);
        for (ComicLabBookVO book : books.subList(from, to)) {
            ComicLabLibraryPageVO.BookSummary summary = new ComicLabLibraryPageVO.BookSummary();
            summary.setTargetId(book.getTargetId());
            summary.setWorkId(book.getWorkId());
            summary.setTitle(book.getTitle());
            summary.setChapterCount(book.getChapterCount());
            summary.setImageCount(book.getImageCount());
            summary.setHasVideo(book.getChapters().stream().anyMatch(chapter ->
                    chapter.getImages().stream().anyMatch(ComicLabLibraryService::isVideoFilename)));
            summary.setHasText(book.getChapters().stream().anyMatch(chapter ->
                    chapter.getImages().stream().anyMatch(name -> name.toLowerCase(Locale.ROOT).endsWith(".txt"))));
            summary.setUpdatedAt(book.getUpdatedAt());
            if (!book.getChapters().isEmpty()) {
                ComicLabBookVO.Chapter first = book.getChapters().get(0);
                Path mediaCover = workDir(book.getTargetId(), book.getWorkId())
                        .resolve("chapter-" + first.getId()).resolve(MEDIA_COVER);
                if (Files.isRegularFile(mediaCover)) {
                    summary.setCoverUrl(imageUrl(book.getTargetId(), book.getWorkId(),
                            first.getId(), MEDIA_COVER));
                } else if (!first.getImages().isEmpty() && IMAGE_NAME.matcher(first.getImages().get(0)).matches()) {
                    summary.setCoverUrl(imageUrl(book.getTargetId(), book.getWorkId(),
                            first.getId(), first.getImages().get(0)));
                }
            }
            result.getBooks().add(summary);
        }
        return result;
    }

    public synchronized ComicLabBookVO getBook(String targetId, long workId) {
        try {
            Path dir = workDir(targetId, workId);
            ComicLabBookVO book = readManifest(dir);
            if (book == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "这本漫画尚未下载到漫画库");
            }
            boolean migrated = false;
            for (ComicLabBookVO.Chapter chapter : book.getChapters()) {
                if (chapter.getImages() == null || chapter.getImages().isEmpty()) {
                    continue;
                }
                chapter.getImages().sort(Comparator.comparingInt(this::imageIndex));
                // 旧清单里记的是 001.ts，首次打开时转封装成 001.mp4 并回写清单，之后直接命中
                List<String> playable = ensureMp4Chapter(
                        dir.resolve("chapter-" + chapter.getId()), chapter.getImages());
                if (playable != chapter.getImages()) {
                    chapter.setImages(playable);
                    chapter.setImageCount(playable.size());
                    migrated = true;
                }
            }
            if (migrated) {
                writeManifest(dir, book);
            }
            return book;
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "读取漫画清单失败：" + e.getMessage());
        }
    }

    public Path resolveImage(String targetId, long workId, long chapterId, String filename) {
        if (workId <= 0 || chapterId <= 0 || filename == null || !MEDIA_NAME.matcher(filename).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "漫画媒体地址无效");
        }
        Path path = workDir(targetId, workId).resolve("chapter-" + chapterId).resolve(filename).normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            throw new BusinessException(ResultCode.NOT_FOUND, "漫画媒体文件不存在");
        }
        return path;
    }

    private void extractArchive(Path archive, Path staging,
                                Map<Long, ComicLabWorkVO.Chapter> sourceChapters,
                                Map<Long, List<String>> downloaded) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                Matcher matcher = ZIP_ENTRY.matcher(entry.getName());
                if (!matcher.matches()) {
                    throw new IOException("ZIP 中存在无法识别的条目：" + entry.getName());
                }
                long chapterId = Long.parseLong(matcher.group(1));
                if (!sourceChapters.containsKey(chapterId)) {
                    throw new IOException("ZIP 章节不在作品目录中：" + chapterId);
                }
                String filename = matcher.group(2);
                Path chapterDir = staging.resolve("chapter-" + chapterId);
                Files.createDirectories(chapterDir);
                Path target = chapterDir.resolve(filename).normalize();
                if (!target.startsWith(staging)) {
                    throw new IOException("ZIP 条目超出漫画库目录");
                }
                try (OutputStream output = Files.newOutputStream(target)) {
                    zip.transferTo(output);
                }
                downloaded.computeIfAbsent(chapterId, key -> new ArrayList<>()).add(filename);
                zip.closeEntry();
            }
        }
    }

    private void replaceChapter(Path staging, Path workDir, long chapterId) throws IOException {
        Path source = staging.resolve("chapter-" + chapterId);
        Path target = workDir.resolve("chapter-" + chapterId);
        Path backup = workDir.resolve(".backup-" + chapterId + "-" + UUID.randomUUID());
        boolean backedUp = false;
        try {
            if (Files.exists(target)) {
                Files.move(target, backup);
                backedUp = true;
            }
            Files.move(source, target);
        } catch (IOException e) {
            if (backedUp && !Files.exists(target) && Files.exists(backup)) {
                Files.move(backup, target);
            }
            throw e;
        } finally {
            deleteRecursively(backup);
        }
    }

    private Comparator<ComicLabBookVO.Chapter> chapterComparator(ComicLabWorkVO catalog) {
        Map<Long, Integer> order = new HashMap<>();
        for (int i = 0; i < catalog.getChapters().size(); i++) {
            order.put(catalog.getChapters().get(i).getId(), i);
        }
        return Comparator.comparingInt((ComicLabBookVO.Chapter chapter) ->
                        order.getOrDefault(chapter.getId(), Integer.MAX_VALUE))
                .thenComparing(ComicLabBookVO.Chapter::getSort, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ComicLabBookVO.Chapter::getId);
    }

    private ComicLabBookVO readManifest(Path workDir) throws IOException {
        Path manifest = workDir.resolve(MANIFEST);
        if (!Files.isRegularFile(manifest)) {
            return null;
        }
        ComicLabBookVO book = objectMapper.readValue(manifest.toFile(), ComicLabBookVO.class);
        if (book.getTargetId() == null || book.getTargetId().isBlank()) {
            book.setTargetId("default");
        }
        return book;
    }

    private void writeManifest(Path workDir, ComicLabBookVO book) throws IOException {
        Files.createDirectories(workDir);
        Path temp = workDir.resolve(MANIFEST + ".tmp");
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), book);
        try {
            Files.move(temp, workDir.resolve(MANIFEST), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, workDir.resolve(MANIFEST), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private Path workDir(String targetId, long workId) {
        String effectiveTarget = targetId == null || targetId.isBlank() ? "default" : targetId;
        if (workId <= 0 || !effectiveTarget.matches("[A-Za-z0-9-]{1,80}")) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "靶场或作品 ID 无效");
        }
        if ("default".equals(effectiveTarget)) {
            return root.resolve("work-" + workId);
        }
        return root.resolve("target-" + effectiveTarget).resolve("work-" + workId);
    }

    private String imageUrl(String targetId, long workId, long chapterId, String filename) {
        return "/api/media/lab/comic/library/" + targetId + "/works/" + workId
                + "/chapters/" + chapterId + "/images/" + filename;
    }

    private int imageIndex(String filename) {
        int dot = filename.indexOf('.');
        return Integer.parseInt(filename.substring(0, dot));
    }

    private void deleteRecursively(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException e) {
            log.warn("清理漫画临时目录失败：{}，原因：{}", directory, e.getMessage());
        }
    }
}
