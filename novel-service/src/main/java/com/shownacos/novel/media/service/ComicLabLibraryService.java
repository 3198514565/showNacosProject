package com.shownacos.novel.media.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.vo.ComicLabBookVO;
import com.shownacos.novel.media.vo.ComicLabLibraryPageVO;
import com.shownacos.novel.media.vo.ComicLabMovieVO;
import com.shownacos.novel.media.vo.ComicLabWorkVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
    private static final Pattern MEDIA_NAME = Pattern.compile("\\d+\\.(?:jpg|jpeg|png|gif|webp|ts)");
    private static final Pattern ZIP_ENTRY = Pattern.compile(
            "chapter-(\\d+)/(\\d+\\.(?:jpg|jpeg|png|gif|webp|ts))");

    private final Path root;
    private final ObjectMapper objectMapper;

    public ComicLabLibraryService(MediaLibraryService mediaLibraryService, ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.root = mediaLibraryService.getRoot().resolve("comic-lab").toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("创建漫画库目录失败：" + root, e);
        }
        log.info("授权靶场漫画库目录：{}", root);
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

            ComicLabBookVO.Chapter chapter = new ComicLabBookVO.Chapter();
            chapter.setId(workId);
            chapter.setTitle(movie.getDuration() == null || movie.getDuration().isBlank()
                    ? "完整视频" : "完整视频 · " + movie.getDuration());
            chapter.setSort(0);
            chapter.setType(2);
            chapter.setPrice(0);
            chapter.setVip(false);
            chapter.setImages(List.of("001.ts"));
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
                    chapter.getImages().stream().anyMatch(filename -> filename.endsWith(".ts"))));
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
            ComicLabBookVO book = readManifest(workDir(targetId, workId));
            if (book == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "这本漫画尚未下载到漫画库");
            }
            for (ComicLabBookVO.Chapter chapter : book.getChapters()) {
                chapter.getImages().sort(Comparator.comparingInt(this::imageIndex));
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
