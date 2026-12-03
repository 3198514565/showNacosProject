package com.shownacos.novel.media.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.service.NovelCrawlerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 授权有声漫 HLS 下载：按播放列表及分片原顺序解密，并直接合并写入 ZIP 条目。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HlsComicMediaService {

    private static final int MAX_PLAYLISTS = 20;
    private static final int MAX_SEGMENTS = 2000;
    private static final int MAX_WORKERS = 6;
    private static final int AES_BLOCK_BYTES = 16;

    private final NovelCrawlerService crawler;

    /**
     * 下载并合并 HLS 分片，ZIP 输出流及线程池的生命周期均由调用方管理。
     */
    public void writeTs(ZipOutputStream zip, ExecutorService pool, int workers, String entryName,
                        List<String> playlistUrls, String pageUrl, List<String> allowedHosts) throws IOException {
        if (playlistUrls == null || playlistUrls.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "HLS 播放列表地址不能为空");
        }
        if (playlistUrls.size() > MAX_PLAYLISTS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "HLS 播放列表数量不能超过 " + MAX_PLAYLISTS);
        }

        int concurrency = Math.max(1, Math.min(workers, MAX_WORKERS));
        Map<String, byte[]> keyCache = new ConcurrentHashMap<>();
        int totalSegments = 0;
        long totalPlaintextBytes = 0L;

        // 每个播放列表拥有独立时间轴，分别保存，避免第二段从 0 开始时造成播放器时长回绕。
        for (int playlistIndex = 0; playlistIndex < playlistUrls.size(); playlistIndex++) {
            List<Segment> segments = new ArrayList<>();
            loadPlaylist(playlistUrls.get(playlistIndex), pageUrl, allowedHosts, segments);
            totalSegments += segments.size();
            if (totalSegments > MAX_SEGMENTS) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "HLS 总分片数不能超过 " + MAX_SEGMENTS);
            }

            String currentEntryName = playlistEntryName(entryName, playlistIndex);
            zip.putNextEntry(new ZipEntry(currentEntryName));
            try {
                totalPlaintextBytes += writeSegments(zip, pool, concurrency, segments,
                        pageUrl, allowedHosts, keyCache);
            } finally {
                zip.closeEntry();
            }
            log.info("有声漫播放列表下载完成：entryName={}，分片数={}", currentEntryName, segments.size());
        }

        log.info("有声漫 HLS 下载完成：entryName={}，播放列表数={}，分片数={}，明文字节数={}",
                entryName, playlistUrls.size(), totalSegments, totalPlaintextBytes);
    }

    /**
     * 流式下载单个 HLS 播放列表并顺序写出解密后的分片，供大体积视频直接写入响应流。
     * 调用方负责关闭输出流与线程池。
     */
    public long writeMediaStream(OutputStream out, ExecutorService pool, int workers, String playlistUrl,
                                 String pageUrl, List<String> allowedHosts) throws IOException {
        List<Segment> segments = new ArrayList<>();
        loadPlaylist(playlistUrl, pageUrl, allowedHosts, segments);
        if (segments.size() > MAX_SEGMENTS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "HLS 总分片数不能超过 " + MAX_SEGMENTS);
        }
        int concurrency = Math.max(1, Math.min(workers, MAX_WORKERS));
        Map<String, byte[]> keyCache = new ConcurrentHashMap<>();
        long written = writeSegments(out, pool, concurrency, segments, pageUrl, allowedHosts, keyCache);
        log.info("视频 HLS 流式下载完成：playlist={}，分片数={}，明文字节数={}",
                playlistUrl, segments.size(), written);
        return written;
    }

    /** 按原始顺序分批并发下载，并按索引顺序写出，返回值是写出的明文字节数。 */
    private long writeSegments(OutputStream out, ExecutorService pool, int concurrency,
                               List<Segment> segments, String pageUrl, List<String> allowedHosts,
                               Map<String, byte[]> keyCache) throws IOException {
        long written = 0L;
        for (int start = 0; start < segments.size(); start += concurrency) {
            int end = Math.min(start + concurrency, segments.size());
            List<Future<byte[]>> futures = new ArrayList<>(end - start);
            for (int i = start; i < end; i++) {
                Segment segment = segments.get(i);
                int segmentIndex = i;
                futures.add(pool.submit(() -> downloadSegment(
                        segment, segmentIndex, pageUrl, allowedHosts, keyCache)));
            }

            // 始终按批次内索引获取结果，完成先后不会影响 TS 字节顺序。
            for (int i = 0; i < futures.size(); i++) {
                byte[] plaintext = awaitSegment(futures.get(i));
                out.write(plaintext);
                written += plaintext.length;
                futures.set(i, null);
            }
        }
        return written;
    }

    private String playlistEntryName(String entryName, int playlistIndex) {
        int separator = entryName.lastIndexOf('/');
        String directory = separator >= 0 ? entryName.substring(0, separator + 1) : "";
        return directory + String.format("%03d.ts", playlistIndex + 1);
    }

    private void loadPlaylist(String rawUrl, String pageUrl, List<String> allowedHosts,
                              List<Segment> segments) {
        String url = requireAllowedUrl(rawUrl, allowedHosts);
        NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(url, pageUrl);
        if (binary == null) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "HLS 播放列表下载结果为空");
        }
        URI playlistUri = requireAllowedUri(binary.getFinalUrl(), allowedHosts);
        byte[] content = binary.getContent();
        if (content == null || content.length == 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "HLS 播放列表不能为空");
        }
        parsePlaylist(content, playlistUri, allowedHosts, segments);
    }

    private void parsePlaylist(byte[] content, URI playlistUri, List<String> allowedHosts,
                               List<Segment> segments) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\ufeff') {
            text = text.substring(1);
        }
        String[] lines = text.split("\\R");
        if (lines.length == 0 || !"#EXTM3U".equals(lines[0].trim())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "HLS 播放列表必须以 #EXTM3U 开头");
        }

        int originalSize = segments.size();
        BigInteger mediaSequence = BigInteger.ZERO;
        KeySpec currentKey = null;

        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.equals("#EXT-X-MAP") || line.startsWith("#EXT-X-MAP:")) {
                throw unsupported("包含 EXT-X-MAP 初始化分片的 HLS");
            }
            if (line.equals("#EXT-X-STREAM-INF") || line.startsWith("#EXT-X-STREAM-INF:")) {
                throw unsupported("包含 EXT-X-STREAM-INF 的多码率主播放列表");
            }
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                mediaSequence = parseMediaSequence(
                        line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
                continue;
            }
            if (line.equals("#EXT-X-KEY") || line.startsWith("#EXT-X-KEY:")) {
                currentKey = parseKey(line, playlistUri, allowedHosts);
                continue;
            }
            if (line.startsWith("#")) {
                continue;
            }

            if (segments.size() >= MAX_SEGMENTS) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "HLS 总分片数不能超过 " + MAX_SEGMENTS);
            }
            String segmentUrl = resolveAndValidate(playlistUri, line, allowedHosts, "分片");
            segments.add(new Segment(segmentUrl, mediaSequence, currentKey));
            mediaSequence = mediaSequence.add(BigInteger.ONE);
        }

        if (segments.size() == originalSize) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "HLS 播放列表不包含任何分片");
        }
    }

    private KeySpec parseKey(String line, URI playlistUri, List<String> allowedHosts) {
        String attributeText = line.length() > "#EXT-X-KEY".length()
                ? line.substring("#EXT-X-KEY:".length()) : "";
        Map<String, String> attributes = parseAttributes(attributeText);
        String method = attributes.get("METHOD");
        if (method == null || method.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "EXT-X-KEY 缺少 METHOD 属性");
        }
        method = method.trim().toUpperCase(Locale.ROOT);
        if ("NONE".equals(method)) {
            return null;
        }
        if (!"AES-128".equals(method)) {
            throw unsupported("HLS 加密方法 " + method);
        }

        String keyUri = attributes.get("URI");
        if (keyUri == null || keyUri.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "AES-128 密钥缺少 URI 属性");
        }
        String keyUrl = resolveAndValidate(playlistUri, keyUri, allowedHosts, "密钥");
        String iv = attributes.get("IV");
        return new KeySpec(keyUrl, iv == null ? null : parseExplicitIv(iv.trim()));
    }

    /** 顺序扫描属性列表，兼容属性乱序、单双引号及引号内逗号。 */
    private Map<String, String> parseAttributes(String text) {
        Map<String, String> attributes = new HashMap<>();
        int position = 0;
        while (position < text.length()) {
            while (position < text.length()
                    && (Character.isWhitespace(text.charAt(position)) || text.charAt(position) == ',')) {
                position++;
            }
            if (position >= text.length()) {
                break;
            }

            int equals = text.indexOf('=', position);
            if (equals < 0) {
                throw invalidAttributes();
            }
            String name = text.substring(position, equals).trim();
            if (name.isEmpty() || name.indexOf(',') >= 0) {
                throw invalidAttributes();
            }

            position = equals + 1;
            while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
                position++;
            }
            if (position >= text.length()) {
                throw invalidAttributes();
            }

            String value;
            char quote = text.charAt(position);
            if (quote == '"' || quote == '\'') {
                int end = text.indexOf(quote, position + 1);
                if (end < 0) {
                    throw invalidAttributes();
                }
                value = text.substring(position + 1, end);
                position = end + 1;
                while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
                    position++;
                }
                if (position < text.length() && text.charAt(position) != ',') {
                    throw invalidAttributes();
                }
            } else {
                int comma = text.indexOf(',', position);
                int end = comma < 0 ? text.length() : comma;
                value = text.substring(position, end).trim();
                position = end;
            }
            if (value.isEmpty()) {
                throw invalidAttributes();
            }
            attributes.put(name.toUpperCase(Locale.ROOT), value);
            if (position < text.length() && text.charAt(position) == ',') {
                position++;
            }
        }
        return attributes;
    }

    private BusinessException invalidAttributes() {
        return new BusinessException(ResultCode.PARAM_ERROR, "EXT-X-KEY 属性格式无效");
    }

    private BigInteger parseMediaSequence(String value) {
        if (!value.matches("\\d+")) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "EXT-X-MEDIA-SEQUENCE 必须为非负整数");
        }
        return new BigInteger(value);
    }

    private byte[] parseExplicitIv(String value) {
        if (value.length() < 3 || !value.startsWith("0x") && !value.startsWith("0X")) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "EXT-X-KEY 的 IV 必须为 0x 开头的十六进制数");
        }
        String hex = value.substring(2);
        if (hex.isEmpty() || hex.length() > AES_BLOCK_BYTES * 2 || !hex.matches("[0-9a-fA-F]+")) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "EXT-X-KEY 的 IV 不能超过 16 字节");
        }
        return toBlock(new BigInteger(hex, 16), "EXT-X-KEY 的 IV 不能超过 16 字节");
    }

    /** 无显式 IV 时，按 HLS 规范使用分片 media sequence 的 128 位大端表示。 */
    private byte[] sequenceIv(BigInteger sequence) {
        return toBlock(sequence, "分片 media sequence 无法转换为 16 字节 IV");
    }

    private byte[] toBlock(BigInteger value, String errorMessage) {
        if (value.signum() < 0 || value.bitLength() > AES_BLOCK_BYTES * 8) {
            throw new BusinessException(ResultCode.PARAM_ERROR, errorMessage);
        }
        byte[] source = value.toByteArray();
        byte[] result = new byte[AES_BLOCK_BYTES];
        int length = Math.min(source.length, result.length);
        System.arraycopy(source, source.length - length, result, result.length - length, length);
        return result;
    }

    private byte[] downloadSegment(Segment segment, int segmentIndex, String pageUrl,
                                   List<String> allowedHosts, Map<String, byte[]> keyCache) {
        NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(segment.url(), pageUrl);
        if (binary == null) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "第 " + (segmentIndex + 1) + " 个 HLS 分片下载结果为空");
        }
        requireAllowedUri(binary.getFinalUrl(), allowedHosts);
        byte[] encrypted = binary.getContent();
        if (encrypted == null || encrypted.length == 0) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "第 " + (segmentIndex + 1) + " 个 HLS 分片内容为空");
        }

        byte[] plaintext = encrypted;
        KeySpec keySpec = segment.key();
        if (keySpec != null) {
            byte[] key = keyCache.computeIfAbsent(keySpec.uri(),
                    uri -> fetchKey(uri, pageUrl, allowedHosts));
            byte[] iv = keySpec.iv() == null ? sequenceIv(segment.mediaSequence()) : keySpec.iv();
            plaintext = decrypt(encrypted, key, iv, segmentIndex);
        }
        if (plaintext.length == 0 || plaintext[0] != 0x47) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "第 " + (segmentIndex + 1) + " 个分片明文不是有效的 MPEG-TS（首字节必须为 0x47）");
        }
        return plaintext;
    }

    private byte[] fetchKey(String url, String pageUrl, List<String> allowedHosts) {
        NovelCrawlerService.BinaryResult binary = crawler.fetchBinary(url, pageUrl);
        if (binary == null) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "HLS 密钥下载结果为空");
        }
        requireAllowedUri(binary.getFinalUrl(), allowedHosts);
        byte[] key = binary.getContent();
        if (key == null || key.length != AES_BLOCK_BYTES) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "HLS AES-128 密钥必须为 16 字节");
        }
        return key;
    }

    /** 每个分片独立创建 Cipher，避免并发任务共享加解密状态。 */
    private byte[] decrypt(byte[] encrypted, byte[] key, byte[] iv, int segmentIndex) {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return cipher.doFinal(encrypted);
        } catch (GeneralSecurityException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "第 " + (segmentIndex + 1) + " 个 HLS 分片 AES 解密失败：" + e.getMessage());
        }
    }

    private byte[] awaitSegment(Future<byte[]> future) throws IOException {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("HLS 分片下载已中断", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof BusinessException businessException) {
                throw businessException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof IOException ioException) {
                throw ioException;
            }
            throw new BusinessException(ResultCode.SYSTEM_ERROR,
                    "HLS 分片处理失败：" + (cause == null ? "未知错误" : cause.getMessage()));
        }
    }

    private String resolveAndValidate(URI playlistUri, String rawUri, List<String> allowedHosts,
                                      String resourceName) {
        if (rawUri == null || rawUri.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, resourceName + "地址不能为空");
        }
        try {
            URI resolved = playlistUri.resolve(rawUri.trim());
            return requireAllowedUrl(resolved.toString(), allowedHosts);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, resourceName + "地址格式无效");
        }
    }

    private String requireAllowedUrl(String rawUrl, List<String> allowedHosts) {
        return requireAllowedUri(rawUrl, allowedHosts).toString();
    }

    /** 下载前及跳转后均执行相同的协议、端口、用户信息及精确域名白名单校验。 */
    private URI requireAllowedUri(String rawUrl, List<String> allowedHosts) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "媒体地址不能为空");
        }
        URI uri;
        try {
            uri = URI.create(crawler.validateAndNormalize(rawUrl.trim()));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "媒体地址格式无效");
        }

        boolean validPort = uri.getPort() == -1 || uri.getPort() == 443;
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !validPort || uri.getUserInfo() != null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "媒体仅允许无用户信息且使用默认端口或 443 的 HTTPS 地址");
        }
        if (!isAllowedHost(uri.getHost(), allowedHosts)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "媒体地址超出授权域名范围：" + uri.getHost());
        }
        return uri;
    }

    private boolean isAllowedHost(String host, List<String> allowedHosts) {
        if (host == null || allowedHosts == null) {
            return false;
        }
        for (String allowedHost : allowedHosts) {
            if (allowedHost != null && host.equalsIgnoreCase(allowedHost)) {
                return true;
            }
        }
        return false;
    }

    private BusinessException unsupported(String detail) {
        return new BusinessException(ResultCode.PARAM_ERROR, "暂不支持" + detail);
    }

    private record Segment(String url, BigInteger mediaSequence, KeySpec key) {
    }

    private record KeySpec(String uri, byte[] iv) {
    }
}
