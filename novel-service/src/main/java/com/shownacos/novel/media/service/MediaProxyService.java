package com.shownacos.novel.media.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.config.NovelCrawlProperties;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 媒体代理：把远程图片 / 视频流式转发给浏览器。
 * 用途：规避防盗链、CORS，并支持通过 Range 请求拖动视频进度。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaProxyService {

    private static final int MAX_REDIRECTS = 4;

    private final NovelCrawlerService crawler;
    private final NovelCrawlProperties properties;
    private final MediaSessionService sessionService;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /**
     * 打开远程资源，返回可直接写入响应的流。
     */
    public ProxyResponse open(String rawUrl, String referer, String range) {
        try {
            return execute(rawUrl, referer, range);
        } catch (BusinessException e) {
            // 部分 CDN 只接受无 Referer 的直连请求，失败后再试一次
            if (referer != null && !referer.isBlank()) {
                log.debug("带 Referer 代理失败，改为不带 Referer 重试：{}（{}）", rawUrl, e.getMessage());
                return execute(rawUrl, null, range);
            }
            throw e;
        }
    }

    private ProxyResponse execute(String rawUrl, String referer, String range) {
        String current = crawler.validateAndNormalize(rawUrl);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            try {
                HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(current))
                        .timeout(Duration.ofMillis(properties.getTimeoutMs()))
                        .header("User-Agent", sessionService.userAgentForUrl(current, properties.getUserAgent()))
                        .header("Accept", "*/*")
                        .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                        .GET();
                // 需要登录才能看的图片：带上该站点的登录 Cookie，避免代理后变成 403 / 登录页
                String cookie = sessionService.cookieForResource(current, referer);
                if (cookie != null && !cookie.isBlank()) {
                    builder.header("Cookie", cookie);
                }
                if (referer != null && !referer.isBlank()) {
                    builder.header("Referer", referer);
                }
                if (range != null && !range.isBlank()) {
                    builder.header("Range", range);
                }

                HttpResponse<InputStream> response =
                        httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                int status = response.statusCode();
                if (status >= 300 && status < 400) {
                    String location = response.headers().firstValue("location").orElse(null);
                    closeQuietly(response.body());
                    if (location == null || location.isBlank()) {
                        throw new BusinessException(ResultCode.REMOTE_ERROR, "远程资源跳转缺少目标地址");
                    }
                    current = crawler.resolveRelative(current, location);
                    continue;
                }
                if (status >= 400) {
                    closeQuietly(response.body());
                    throw new BusinessException(ResultCode.REMOTE_ERROR,
                            "远程资源返回 HTTP " + status + "：" + current);
                }
                return new ProxyResponse(status,
                        response.headers().firstValue("content-type").orElse("application/octet-stream"),
                        response.headers().firstValueAsLong("content-length").orElse(-1L),
                        response.headers().firstValue("content-range").orElse(null),
                        response.headers().firstValue("accept-ranges").orElse("bytes"),
                        response.body(),
                        current);
            } catch (IOException e) {
                // 部分 CDN 对 Java HttpClient（HTTP/2）不友好，退回与打包下载一致的抓取方式
                return fallback(current, referer, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException(ResultCode.SYSTEM_ERROR, "资源请求已中断");
            }
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR, "远程资源跳转次数过多");
    }

    private ProxyResponse fallback(String url, String referer, IOException cause) {
        try {
            NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(url, referer);
            byte[] content = binary.getContent();
            String contentType = binary.getContentType() == null
                    ? "application/octet-stream" : binary.getContentType();
            log.debug("代理请求失败，改用抓取器重试：{}（{}）", url, cause.getMessage());
            return new ProxyResponse(200, contentType, content.length, null, "none",
                    new ByteArrayInputStream(content), binary.getFinalUrl());
        } catch (RuntimeException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "远程资源读取失败：" + cause.getMessage() + "（" + url + "）");
        }
    }

    private void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // 忽略关闭异常
        }
    }

    public record ProxyResponse(int status, String contentType, long contentLength, String contentRange,
                                String acceptRanges, InputStream body, String finalUrl) {
    }
}
