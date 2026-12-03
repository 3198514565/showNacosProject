package com.shownacos.novel.media.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.novel.media.vo.GalleryPreviewVO;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 图集打包下载：按「下一页」连续抓取，图片并发下载后写入 ZIP 流。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaDownloadService {

    private static final int MAX_PAGES = 50;

    private final MediaCrawlerService mediaCrawlerService;
    private final MediaLibraryService mediaLibraryService;
    /** 图片下载并发数，沿用抓取配置 */
    @Value("${novel.crawl.concurrency:4}")
    private int concurrency;

    /**
     * 将图集写入 ZIP 输出流，返回打包统计。
     *
     * @param firstPage 已解析好的第一页，避免重复抓取
     */
    public ZipSummary writeZip(GalleryPreviewVO firstPage, Integer maxPages, OutputStream out) throws IOException {
        // 先写临时文件，成功后再回写给响应，避免全部失败时把空 ZIP 提交给浏览器
        Path temp = Files.createTempFile("gallery-", ".zip");
        try {
            ZipSummary summary = buildZip(firstPage, maxPages, temp);
            Files.copy(temp, out);
            out.flush();
            return summary;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private ZipSummary buildZip(GalleryPreviewVO firstPage, Integer maxPages, Path target) throws IOException {
        int pageLimit = maxPages == null ? 20 : Math.max(1, Math.min(maxPages, MAX_PAGES));
        int pages = 0;
        int saved = 0;
        int failed = 0;

        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, concurrency));
        ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target), StandardCharsets.UTF_8);
        try {
            GalleryPreviewVO page = firstPage;
            Set<String> visitedPages = new HashSet<>();

            while (page != null && pages < pageLimit) {
                visitedPages.add(page.getPageUrl());
                pages++;
                ZipPageResult result = writePage(zip, pool, page, pages);
                saved += result.saved();
                failed += result.failed();

                String next = page.getNextPageUrl();
                if (next == null || next.isBlank() || visitedPages.contains(next)) {
                    break;
                }
                try {
                    page = mediaCrawlerService.parseGallery(next);
                } catch (BusinessException e) {
                    log.warn("连续抓取图集失败，已停止：{}，原因：{}", next, e.getMessage());
                    break;
                }
            }
            zip.finish();
        } finally {
            pool.shutdownNow();
            closeQuietly(zip);
        }

        if (saved == 0) {
            throw new BusinessException(com.shownacos.common.result.ResultCode.REMOTE_ERROR,
                    "图片全部下载失败，请确认目标站点允许直接访问图片");
        }
        return new ZipSummary(pages, saved, failed);
    }

    /**
     * 按用户提供的图片直链表并发下载并打包为 ZIP。
     */
    public ZipSummary writeZipFromUrls(List<String> urls, OutputStream out) throws IOException {
        Path temp = Files.createTempFile("gallery-urls-", ".zip");
        try {
            ZipSummary summary = buildZipFromUrls(urls, temp);
            Files.copy(temp, out);
            out.flush();
            return summary;
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private ZipSummary buildZipFromUrls(List<String> urls, Path target) throws IOException {
        List<String> links = new ArrayList<>();
        for (String url : urls) {
            if (url != null && !url.isBlank()) {
                links.add(url.trim());
            }
            if (links.size() >= 500) {
                break;
            }
        }

        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, concurrency));
        ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target), StandardCharsets.UTF_8);
        int saved = 0;
        int failed = 0;
        try {
            List<Future<NovelCrawlerService.BinaryResult>> futures = new ArrayList<>();
            for (String link : links) {
                futures.add(pool.submit(() -> mediaCrawlerService.downloadImage(link, null)));
            }
            for (int i = 0; i < futures.size(); i++) {
                NovelCrawlerService.BinaryResult binary;
                try {
                    binary = futures.get(i).get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("图片下载已中断", e);
                } catch (Exception e) {
                    log.warn("图片下载失败：{}，原因：{}", links.get(i), e.getMessage());
                    failed++;
                    continue;
                }
                if (binary == null || binary.getContent() == null || binary.getContent().length == 0) {
                    failed++;
                    continue;
                }
                String entryName = String.format("img-%03d.%s",
                        i + 1, extensionOf(binary.getContentType(), links.get(i)));
                zip.putNextEntry(new ZipEntry(entryName));
                zip.write(binary.getContent());
                zip.closeEntry();
                mediaLibraryService.save("image", entryName, binary.getContent());
                saved++;
            }
            zip.finish();
        } finally {
            pool.shutdownNow();
            closeQuietly(zip);
        }

        if (saved == 0) {
            throw new BusinessException(com.shownacos.common.result.ResultCode.REMOTE_ERROR,
                    "图片全部下载失败，请确认图片地址可直接访问");
        }
        return new ZipSummary(1, saved, failed);
    }

    private void closeQuietly(ZipOutputStream zip) {
        try {
            zip.close();
        } catch (IOException e) {
            log.warn("关闭 ZIP 流出错：{}", e.getMessage());
        }
    }

    private ZipPageResult writePage(ZipOutputStream zip, ExecutorService pool, GalleryPreviewVO page, int pageIndex)
            throws IOException {
        List<Future<NovelCrawlerService.BinaryResult>> futures = new ArrayList<>();
        List<String> imageUrls = new ArrayList<>();
        for (GalleryPreviewVO.ImageItemVO image : page.getImages()) {
            imageUrls.add(image.getUrl());
            futures.add(pool.submit(() -> mediaCrawlerService.downloadImage(image.getUrl(), page.getPageUrl())));
        }

        int saved = 0;
        int failed = 0;
        for (int i = 0; i < futures.size(); i++) {
            NovelCrawlerService.BinaryResult binary;
            try {
                binary = futures.get(i).get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("图集下载已中断", e);
            } catch (Exception e) {
                log.warn("图片下载失败：{}，原因：{}", imageUrls.get(i), e.getMessage());
                failed++;
                continue;
            }
            if (binary == null || binary.getContent() == null || binary.getContent().length == 0) {
                failed++;
                continue;
            }
            String entryName = String.format("page-%02d-img-%03d.%s",
                    pageIndex, i + 1, extensionOf(binary.getContentType(), imageUrls.get(i)));
            zip.putNextEntry(new ZipEntry(entryName));
            zip.write(binary.getContent());
            zip.closeEntry();
            mediaLibraryService.save("image", entryName.replace('/', '-'), binary.getContent());
            saved++;
        }
        return new ZipPageResult(saved, failed);
    }

    private String extensionOf(String contentType, String url) {
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (type.contains("jpeg")) {
            return "jpg";
        }
        if (type.contains("png")) {
            return "png";
        }
        if (type.contains("gif")) {
            return "gif";
        }
        if (type.contains("webp")) {
            return "webp";
        }
        if (type.contains("avif")) {
            return "avif";
        }
        if (type.contains("bmp")) {
            return "bmp";
        }
        String lower = url.toLowerCase(Locale.ROOT);
        for (String ext : List.of("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp")) {
            if (lower.contains("." + ext)) {
                return "jpeg".equals(ext) ? "jpg" : ext;
            }
        }
        return "jpg";
    }

    private record ZipPageResult(int saved, int failed) {
    }

    public record ZipSummary(int pages, int images, int failed) {
    }
}
