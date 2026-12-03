package com.shownacos.novel.media.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 用户设置存储：主题、提示词库、搜索模板等原本散落在浏览器 localStorage 的数据，
 * 统一落到服务端文件里，刷新页面 / 换浏览器 / 清缓存都不会丢。
 * <p>
 * 前端 localStorage 只在首次做一次性迁移，之后读写全部走这里。
 */
@Slf4j
@Service
public class UserSettingsService {

    private static final String FILE_NAME = "user-settings.json";

    /** key 只允许小写字母、数字、下划线、点和短横线 */
    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_.-]{0,63}$");

    /** 单个设置的 JSON 上限，防止把文件写爆 */
    private static final int MAX_VALUE_CHARS = 512 * 1024;

    /** 允许的 key 白名单，新增设置项需要在这里登记 */
    private static final Set<String> ALLOWED_KEYS = Set.of(
            "theme",                 // 亮色 / 暗色
            "prompt_libraries",      // 动作 / 场景 / 风格 / 光影 词库
            "negatives",             // 常用负面词
            "search_templates",      // 图片 / 视频页搜索模板
            "saved_sites",           // 解析成功过的站点收藏
            "novel_reader_settings", // 小说阅读器字号 / 行距 / 背景
            "novel_reader_progress", // 本地小说阅读进度（书 id → 章节 id）
            "novel_online_progress"  // 在线小说阅读进度（书籍地址 → 章节下标）
    );

    private final Path file;
    private final ObjectMapper objectMapper;

    public UserSettingsService(MediaLibraryService mediaLibraryService, ObjectMapper objectMapper) {
        this.file = mediaLibraryService.getRoot().resolve(FILE_NAME);
        this.objectMapper = objectMapper;
    }

    /** 全部设置，前端启动时一次拿全，减少首屏请求 */
    public synchronized Map<String, JsonNode> all() {
        Map<String, JsonNode> data = read();
        Map<String, JsonNode> result = new LinkedHashMap<>();
        for (String key : ALLOWED_KEYS) {
            JsonNode value = data.get(key);
            if (value != null && !value.isNull()) {
                result.put(key, value);
            }
        }
        return result;
    }

    /** 读取单个设置，不存在时返回 null */
    public synchronized JsonNode get(String key) {
        requireValidKey(key);
        return read().get(key);
    }

    /** 保存单个设置；传 null 表示删除 */
    public synchronized void put(String key, JsonNode value) {
        requireValidKey(key);
        if (value != null && value.toString().length() > MAX_VALUE_CHARS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "设置内容过大（上限 512KB）：" + key);
        }
        Map<String, JsonNode> data = read();
        if (value == null || value.isNull()) {
            data.remove(key);
        } else {
            data.put(key, value);
        }
        write(data);
    }

    private void requireValidKey(String key) {
        if (key == null || !KEY_PATTERN.matcher(key).matches()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "非法的设置名：" + key);
        }
        if (!ALLOWED_KEYS.contains(key)) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "未登记的设置名：" + key + "，可用：" + String.join(", ", ALLOWED_KEYS));
        }
    }

    private Map<String, JsonNode> read() {
        if (!Files.exists(file)) {
            return new LinkedHashMap<>();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            if (json == null || json.isBlank()) {
                return new LinkedHashMap<>();
            }
            JsonNode root = objectMapper.readTree(json);
            if (root == null || !root.isObject()) {
                return new LinkedHashMap<>();
            }
            Map<String, JsonNode> data = new LinkedHashMap<>();
            root.fields().forEachRemaining(entry -> data.put(entry.getKey(), entry.getValue()));
            return data;
        } catch (IOException e) {
            // 文件损坏时不能让接口 500，返回空并保留原文件供排查
            log.warn("读取用户设置失败：{}，原因：{}", file, e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /** 先写临时文件再原子替换，避免写一半时进程被杀导致设置损坏 */
    private void write(Map<String, JsonNode> data) {
        try {
            Files.createDirectories(file.getParent());
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(data);
            Path temp = file.resolveSibling(FILE_NAME + ".tmp");
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "设置保存失败，无法写入磁盘：" + e.getMessage());
        }
    }
}
