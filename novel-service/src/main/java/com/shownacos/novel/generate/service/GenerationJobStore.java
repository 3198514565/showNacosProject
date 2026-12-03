package com.shownacos.novel.generate.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.novel.generate.dto.GenerateRequest;
import com.shownacos.novel.generate.vo.GenerationJobVO;
import com.shownacos.novel.media.service.MediaLibraryService;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 生成任务落盘：任务表以前只放内存，服务一重启（IDE 里改代码重启是常态）队列和失败原因就全丢，
 * 排查「明明在跑却说没了」非常困难。现在每次状态变化都写一份 JSON 到媒体库根目录。
 * <p>
 * 这里同时保存提交时的完整参数（{@link GenerateRequest}），
 * 这样重启后还能对失败段重试、按历史记录找回已产出的文件。
 * </p>
 */
@Slf4j
@Service
public class GenerationJobStore {

    private static final String FILE_NAME = "generation-jobs.json";

    private final Path file;
    private final ObjectMapper objectMapper;

    public GenerationJobStore(MediaLibraryService mediaLibraryService, ObjectMapper objectMapper) {
        this.file = mediaLibraryService.getRoot().resolve(FILE_NAME);
        this.objectMapper = objectMapper;
    }

    /** 落盘结构：任务 + 当时的提交参数 */
    @Data
    public static class PersistedJob {
        private GenerationJobVO job;
        private GenerateRequest request;
    }

    /** 读取全部历史任务；文件不存在或损坏时返回空列表，不影响服务启动 */
    public synchronized List<PersistedJob> load() {
        if (!Files.exists(file)) {
            return new ArrayList<>();
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            if (json == null || json.isBlank()) {
                return new ArrayList<>();
            }
            List<?> raw = objectMapper.readValue(json, List.class);
            List<PersistedJob> result = new ArrayList<>();
            for (Object item : raw) {
                PersistedJob stored = objectMapper.convertValue(item, PersistedJob.class);
                if (stored != null && stored.getJob() != null && stored.getJob().getId() != null) {
                    result.add(stored);
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("读取生成任务记录失败：{}，原因：{}", file, e.getMessage());
            return new ArrayList<>();
        }
    }

    /** 覆盖写入；先写临时文件再原子替换，避免进程被杀时留下半个 JSON */
    public synchronized void save(Collection<PersistedJob> jobs) {
        try {
            Files.createDirectories(file.getParent());
            String json = objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(new ArrayList<>(jobs));
            Path temp = file.resolveSibling(FILE_NAME + ".tmp");
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // 落盘失败不能让生成任务本身失败
            log.warn("保存生成任务记录失败：{}，原因：{}", file, e.getMessage());
        }
    }

    /** 供调试 / 排查时确认文件位置 */
    public Path file() {
        return file;
    }

    /** 空任务的占位，避免序列化 null 列表 */
    public static List<PersistedJob> empty() {
        return List.of();
    }

    /** 只保留给定数量的最近任务，避免文件无限膨胀 */
    public static List<PersistedJob> limit(List<PersistedJob> jobs, int max) {
        if (jobs.size() <= max) {
            return jobs;
        }
        return new ArrayList<>(jobs.subList(jobs.size() - max, jobs.size()));
    }

    /** 判断任务是否还在跑（重启恢复时用于区分「中断」与「已结束」） */
    public static boolean isActive(GenerationJobVO job) {
        return job != null && ("queued".equals(job.getStatus()) || "running".equals(job.getStatus()));
    }
}
