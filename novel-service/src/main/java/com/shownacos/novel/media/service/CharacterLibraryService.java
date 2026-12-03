package com.shownacos.novel.media.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.media.dto.CharacterSaveRequest;
import com.shownacos.novel.media.vo.CharacterVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 自定义角色库：角色存在服务端磁盘上（characters.json），刷新页面、换浏览器都不会丢。
 * <p>
 * 早期版本只写浏览器 localStorage，一旦存储超限或清缓存，新增的角色就没了。
 * 现在服务端是唯一可信数据源，浏览器 localStorage 只作为离线兜底缓存。
 */
@Slf4j
@Service
public class CharacterLibraryService {

    /** 角色库文件名，放在媒体库目录下 */
    private static final String FILE_NAME = "characters.json";

    /** 被用户删掉的预设角色 id 记录，预设写在代码里，只能靠这份“墓碑”列表隐藏 */
    private static final String HIDDEN_FILE_NAME = "characters-hidden.json";

    /** 最多保存的自定义角色数量，防止头像 base64 把文件撑爆 */
    private static final int MAX_CUSTOM_CHARACTERS = 200;

    private static final String CUSTOM_PREFIX = "custom_";

    private final Path file;
    private final Path hiddenFile;
    private final ObjectMapper objectMapper;

    public CharacterLibraryService(MediaLibraryService mediaLibraryService, ObjectMapper objectMapper) {
        this.file = mediaLibraryService.getRoot().resolve(FILE_NAME);
        this.hiddenFile = mediaLibraryService.getRoot().resolve(HIDDEN_FILE_NAME);
        this.objectMapper = objectMapper;
    }

    /**
     * 预设角色：后端内置，任何浏览器第一次打开都能看到。
     */
    private List<CharacterVO> presetCharacters() {
        List<CharacterVO> presets = new ArrayList<>();

        CharacterVO c1 = new CharacterVO();
        c1.setId("hero_01");
        c1.setName("赛博浪客");
        c1.setAvatar("https://api.dicebear.com/7.x/avataaars/svg?seed=Felix");
        c1.setDescription("1.8m male, short black hair, wearing a worn leather jacket, cybernetic arm, glowing blue eyes");
        c1.setGender("male");
        c1.setCustom(false);
        presets.add(c1);

        CharacterVO c2 = new CharacterVO();
        c2.setId("hero_02");
        c2.setName("精灵游侠");
        c2.setAvatar("https://api.dicebear.com/7.x/avataaars/svg?seed=Luna");
        c2.setDescription("slender female elf, long silver hair, green eyes, wearing a green cloak, holding a wooden bow");
        c2.setGender("female");
        c2.setCustom(false);
        presets.add(c2);

        return presets;
    }

    /**
     * 预设角色 + 已保存的自定义角色（用户删掉的预设角色不再返回）
     */
    public synchronized List<CharacterVO> list() {
        List<String> hidden = readHidden();
        List<CharacterVO> result = presetCharacters().stream()
                .filter(item -> !hidden.contains(item.getId()))
                .collect(Collectors.toList());
        result.addAll(readCustom());
        return result;
    }

    /**
     * 新增 / 修改自定义角色，返回落盘后的完整对象
     */
    public synchronized CharacterVO save(CharacterSaveRequest request) {
        String name = request.getName() == null ? "" : request.getName().trim();
        String description = request.getDescription() == null ? "" : request.getDescription().trim();
        if (name.isEmpty() || description.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "角色名称和外貌描述不能为空");
        }

        List<CharacterVO> customs = readCustom();
        String id = request.getId() == null ? "" : request.getId().trim();

        CharacterVO target;
        if (id.isEmpty()) {
            target = new CharacterVO();
            target.setId(CUSTOM_PREFIX + System.currentTimeMillis() + "_" + (int) (Math.random() * 900 + 100));
            customs.add(0, target);
        } else {
            if (!id.startsWith(CUSTOM_PREFIX)) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "预设角色不可修改，可复制后另存为自定义角色");
            }
            target = customs.stream().filter(item -> id.equals(item.getId())).findFirst().orElse(null);
            if (target == null) {
                // 浏览器本地新增、还没同步上来的情况：按前端传来的 id 追加
                target = new CharacterVO();
                target.setId(id);
                customs.add(0, target);
            }
        }

        target.setName(name);
        target.setDescription(description);
        target.setAvatar(normalizeAvatar(request.getAvatar()));
        target.setNegativeDescription(trimToEmpty(request.getNegativeDescription()));
        target.setGender(trimToEmpty(request.getGender()));
        target.setCustom(true);

        if (customs.size() > MAX_CUSTOM_CHARACTERS) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "自定义角色最多 " + MAX_CUSTOM_CHARACTERS + " 个，请先删除不用的角色");
        }

        writeCustom(customs);
        return target;
    }

    /**
     * 删除角色：自定义角色直接删；预设角色记一条隐藏记录后不再返回
     */
    public synchronized void delete(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        String key = id.trim();

        if (key.startsWith(CUSTOM_PREFIX)) {
            List<CharacterVO> customs = readCustom();
            List<CharacterVO> remaining = customs.stream()
                    .filter(item -> !Objects.equals(item.getId(), key))
                    .collect(Collectors.toList());
            if (remaining.size() == customs.size()) {
                // 已经不存在时直接成功，避免前端重复删除时报错
                return;
            }
            writeCustom(remaining);
            return;
        }

        // 预设角色：不能真的从代码里删掉，改为记录隐藏
        boolean isPreset = presetCharacters().stream().anyMatch(item -> key.equals(item.getId()));
        if (!isPreset) {
            return;
        }
        List<String> hidden = readHidden();
        if (!hidden.contains(key)) {
            hidden.add(key);
            writeHidden(hidden);
        }
    }

    /**
     * 头像允许为空；单个头像过大时只保留描述，避免整个角色库文件写不进去
     */
    private String normalizeAvatar(String avatar) {
        String value = trimToEmpty(avatar);
        // base64 头像上限 2MB（前端压缩后通常只有几十 KB）
        if (value.length() > 2 * 1024 * 1024) {
            log.warn("角色头像过大（{} 字节），已忽略头像只保存文字设定", value.length());
            return "";
        }
        return value;
    }

    private String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private List<CharacterVO> readCustom() {
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            if (json == null || json.isBlank()) {
                return new ArrayList<>();
            }
            List<CharacterVO> list = objectMapper.readValue(json, new TypeReference<List<CharacterVO>>() {
            });
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        } catch (IOException e) {
            // 文件损坏时不能让整个接口 500，返回空列表并保留原文件供人工排查
            log.warn("读取角色库失败：{}，原因：{}", file, e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * 先写临时文件再原子替换，避免写一半时进程被杀导致角色库损坏
     */
    private void writeCustom(List<CharacterVO> customs) {
        writeJson(file, customs, "角色保存失败，无法写入磁盘：");
    }

    /** 被删掉的预设角色 id 列表 */
    private List<String> readHidden() {
        if (!Files.exists(hiddenFile)) {
            return new ArrayList<>();
        }
        try {
            String json = Files.readString(hiddenFile, StandardCharsets.UTF_8);
            if (json == null || json.isBlank()) {
                return new ArrayList<>();
            }
            List<String> list = objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
            return list == null ? new ArrayList<>() : new ArrayList<>(list);
        } catch (IOException e) {
            log.warn("读取预设角色隐藏记录失败：{}，原因：{}", hiddenFile, e.getMessage());
            return new ArrayList<>();
        }
    }

    private void writeHidden(List<String> hidden) {
        writeJson(hiddenFile, hidden, "预设角色删除失败，无法写入磁盘：");
    }

    private void writeJson(Path target, Object data, String errorPrefix) {
        try {
            Files.createDirectories(target.getParent());
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(data);
            Path temp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, errorPrefix + e.getMessage());
        }
    }
}
