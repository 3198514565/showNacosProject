package com.shownacos.novel.generate.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.generate.config.GenerateProperties;
import com.shownacos.novel.generate.dto.GenerateRequest;
import com.shownacos.novel.generate.dto.ReplayRequest;
import com.shownacos.novel.generate.vo.GenerateStatusVO;
import com.shownacos.novel.generate.vo.GenerationItemVO;
import com.shownacos.novel.generate.vo.GenerationJobVO;
import com.shownacos.novel.generate.vo.WorkflowOptionVO;
import com.shownacos.novel.generate.vo.WorkflowRequirementVO;
import com.shownacos.novel.media.service.MediaLibraryService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 生成任务的提交、排队、执行与恢复。
 * <p>
 * 相比早期版本做了三件事：
 * <ol>
 *   <li><b>任务落盘</b>：每次状态变化都写 {@code generation-jobs.json}，重启后队列和失败原因还在；</li>
 *   <li><b>队列可见</b>：任务区分 queued / running，前端能看到「前面还有几个」并取消；</li>
 *   <li><b>可恢复</b>：每张图记录 seed 与 ComfyUI 的 prompt_id，失败后可只重试失败段，
 *       也能按历史记录把「已产出但没下载成功」的图找回来。</li>
 * </ol>
 * </p>
 */
@Slf4j
@Service
public class GenerationService {

    private static final int DEFAULT_IMAGE_SIZE = 768;
    private static final int DEFAULT_VIDEO_WIDTH = 640;
    private static final int DEFAULT_VIDEO_HEIGHT = 384;
    private static final int DEFAULT_VIDEO_FRAMES = 25;
    private static final int VIDEO_FPS = 24;

    private final TextSegmentService textSegmentService;
    private final ComfyUIClient comfyUIClient;
    private final ComfyWorkflowFactory workflowFactory;
    private final ComfyWorkflowService workflowService;
    private final MediaLibraryService mediaLibraryService;
    private final GenerateProperties properties;
    private final GenerationJobStore jobStore;

    /** 所有任务（含已结束），按创建顺序 */
    private final Map<String, JobEntry> jobs = new LinkedHashMap<>();
    /** 排队中的任务 id，队首是下一个执行的 */
    private final Deque<String> queue = new ArrayDeque<>();
    private final Object lock = new Object();

    private Thread worker;
    private volatile boolean running = true;
    /** 当前正在执行的任务 id，用于给排队任务算「前面还有几个」 */
    private String runningJobId;
    /** 启动恢复后尝试自动找回中断任务里已产出的图 */
    private volatile boolean recoverOnStart;

    private static final class JobEntry {
        final GenerationJobVO job;
        final GenerateRequest request;
        volatile boolean cancelRequested;
        volatile String currentPromptId;

        JobEntry(GenerationJobVO job, GenerateRequest request) {
            this.job = job;
            this.request = request;
        }
    }

    public GenerationService(TextSegmentService textSegmentService, ComfyUIClient comfyUIClient,
                             ComfyWorkflowFactory workflowFactory, ComfyWorkflowService workflowService,
                             MediaLibraryService mediaLibraryService, GenerateProperties properties,
                             GenerationJobStore jobStore) {
        this.textSegmentService = textSegmentService;
        this.comfyUIClient = comfyUIClient;
        this.workflowFactory = workflowFactory;
        this.workflowService = workflowService;
        this.mediaLibraryService = mediaLibraryService;
        this.properties = properties;
        this.jobStore = jobStore;
    }

    @PostConstruct
    public void start() {
        recoverPersisted();
        worker = new Thread(this::workerLoop, "comfy-generate");
        worker.setDaemon(true);
        worker.start();
        log.info("生成任务队列已启动，历史任务 {} 个", jobs.size());
    }

    @PreDestroy
    public void shutdown() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
    }

    // ==================================================================
    // 查询
    // ==================================================================

    public GenerateStatusVO status() {
        ComfyUIClient.ComfyStatus status = comfyUIClient.probe();
        GenerateStatusVO vo = new GenerateStatusVO();
        vo.setAvailable(status.available());
        vo.setUrl(properties.getComfyUrl());
        vo.setVersion(status.version());
        vo.setCheckpoints(status.checkpoints());
        vo.setImageModels(status.unets());
        vo.setVideoModels(status.checkpoints());
        String imageModel = workflowFactory.resolveImageModel(status);
        String videoModel = workflowFactory.resolveVideoModel(status);
        vo.setImageReady(imageModel != null);
        vo.setVideoReady(videoModel != null);
        if (!status.available()) {
            vo.setMessage(status.error());
        } else if (imageModel == null && videoModel == null) {
            vo.setMessage("本机 ComfyUI 没有可用的生成模型，请先下载图片模型（Z-Image / SD）或视频模型（LTXV）");
        } else if (imageModel == null) {
            vo.setMessage("本机只有视频模型（LTXV），暂时只能生成视频");
        } else if (videoModel == null) {
            vo.setMessage("本机只有图片模型，暂时只能生成图片");
        }
        return vo;
    }

    public List<String> split(String text, int expected) {
        return textSegmentService.split(text, expected, properties.getMaxSegments());
    }

    public GenerationJobVO job(String id) {
        synchronized (lock) {
            JobEntry entry = jobs.get(id);
            if (entry == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "任务不存在或已过期");
            }
            return snapshot(entry);
        }
    }

    /** 最近任务（含排队中 / 已完成），刷新页面后前端据此恢复任务面板 */
    public List<GenerationJobVO> jobs() {
        synchronized (lock) {
            List<GenerationJobVO> list = new ArrayList<>();
            for (JobEntry entry : jobs.values()) {
                list.add(snapshot(entry));
            }
            list.sort(Comparator.comparingLong(GenerationJobVO::getCreatedAt).reversed());
            return list;
        }
    }

    // ==================================================================
    // 提交 / 队列
    // ==================================================================

    public GenerationJobVO submit(GenerateRequest request) {
        ComfyUIClient.ComfyStatus status = comfyUIClient.probe();
        if (!status.available()) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, status.error());
        }
        String refImage = firstNonBlank(request.getRefImage(), request.getImageName());
        boolean hasImage = refImage != null;
        // 参考图尺寸用于「等比缩放 + 补边」，提交时读一次并跟着请求一起存，
        // 这样重试 / 再来一张 / 服务重启后都不用再读
        if (refImage != null && (request.getRefWidth() == null || request.getRefHeight() == null)) {
            int[] size = comfyUIClient.imageSize(refImage);
            if (size != null) {
                request.setRefWidth(size[0]);
                request.setRefHeight(size[1]);
            }
        }

        // 工作流选择：只有用户主动选中才用工作流，不选就走内置流程
        ComfyWorkflowService.Prepared prepared = null;
        WorkflowOptionVO chosen = null;
        String mode;
        List<WorkflowOptionVO> options = workflowService.list();
        String requested = request.getWorkflow();
        if (requested != null && !requested.isBlank()) {
            chosen = options.stream()
                    .filter(option -> option.getId().equals(requested) || option.getName().equals(requested))
                    .findFirst()
                    .orElseThrow(() -> new BusinessException(ResultCode.PARAM_ERROR,
                            "工作流不存在或已被删除：" + requested));
        }
        String model = null;
        if (chosen != null) {
            if (chosen.isNeedsImage() && !hasImage) {
                throw new BusinessException(ResultCode.PARAM_ERROR,
                        "工作流「" + chosen.getName() + "」需要一张输入图片，请先上传参考图");
            }
            WorkflowRequirementVO requirement = workflowService.requirements(chosen.getId());
            if (!requirement.getMissingModels().isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "工作流「" + chosen.getName() + "」在本机缺少模型："
                        + String.join("、", requirement.getMissingModels()));
            }
            prepared = workflowService.load(chosen.getId());
            mode = chosen.getKind();
        } else {
            mode = workflowService.resolveKind(request.getMode(), request.getText());
            model = "video".equals(mode)
                    ? workflowFactory.resolveVideoModel(status)
                    : workflowFactory.resolveImageModel(status);
            if (model == null) {
                throw new BusinessException(ResultCode.REMOTE_ERROR, "video".equals(mode)
                        ? "本机 ComfyUI 没有视频模型（LTXV），请先安装后再生成视频"
                        : "本机 ComfyUI 没有可用的图片模型（Z-Image / SD），请先安装后再生成图片");
            }
        }

        if (request.isFaceSwap()) {
            if (!hasImage) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "保脸模式需要先上传一张脸部参考图");
            }
            if ("video".equals(mode) || (prepared != null && "video".equals(prepared.kind()))) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "保脸模式只支持生成图片");
            }
            boolean reactorAvailable = comfyUIClient.hasFaceSwapNode();
            if (prepared != null && !reactorAvailable) {
                throw new BusinessException(ResultCode.REMOTE_ERROR,
                        "自定义工作流只能在原工作流末尾接入 ReActor 保脸，本机未检测到该节点；"
                                + "请安装 ComfyUI-ReActor，或取消自定义工作流后使用内置保脸流程");
            }
            if (!reactorAvailable && comfyUIClient.qwenEditModels() == null) {
                throw new BusinessException(ResultCode.REMOTE_ERROR,
                        "保脸模式需要本机安装 Qwen-Image-Edit 模型（qwen_image_edit + qwen_2.5_vl + vae）"
                                + "或 ReActor 换脸节点，两者都没有，请先装一个");
            }
        }

        List<String> segments;
        // 前端传了几段就信几段，不再做二次切分
        if (request.getSegments() > 1) {
            String[] parts = request.getText().split("\\n\\n");
            segments = List.of(parts);
        } else {
            segments = List.of(request.getText());
        }
        if (segments.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "请输入要生成的内容");
        }

        GenerationJobVO job = new GenerationJobVO();
        job.setId(UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        job.setMode(mode);
        job.setWorkflow(chosen != null ? chosen.getName()
                : ("video".equals(mode) ? "内置文生视频" : "内置文生图"));
        job.setWorkflowId(chosen != null ? chosen.getId() : null);
        job.setTotal(segments.size());
        job.setStatus("queued");
        for (int i = 0; i < segments.size(); i++) {
            GenerationItemVO item = new GenerationItemVO();
            item.setIndex(i + 1);
            item.setText(segments.get(i));
            job.getItems().add(item);
        }

        JobEntry entry = new JobEntry(job, request);
        synchronized (lock) {
            jobs.put(job.getId(), entry);
            queue.addLast(job.getId());
            trimJobs();
            persist();
            lock.notifyAll();
        }
        log.info("提交生成任务：{}，模式={}，工作流={}，段数={}，排队位置={}",
                job.getId(), mode, job.getWorkflow(), segments.size(), snapshot(entry).getQueuePosition());
        return snapshot(entry);
    }

    /**
     * 取消任务：排队中的直接出队；正在跑的会通知 ComfyUI 中断，
     * 当前这张记为取消，后面的段不再执行。
     */
    public GenerationJobVO cancel(String id) {
        synchronized (lock) {
            JobEntry entry = require(id);
            if (!isActive(entry.job)) {
                return snapshot(entry);
            }
            entry.cancelRequested = true;
            if (queue.remove(id)) {
                // 还没开始跑：直接收尾
                failPending(entry, "已取消");
                finish(entry);
                persist();
                return snapshot(entry);
            }
            entry.job.setMessage("正在取消，等待当前这张结束…");
            persist();
        }
        // 中断 ComfyUI 当前执行，避免白等一张图
        String promptId;
        synchronized (lock) {
            promptId = jobs.containsKey(id) ? jobs.get(id).currentPromptId : null;
        }
        if (promptId != null) {
            comfyUIClient.cancel(promptId);
        }
        return job(id);
    }

    /**
     * 只重试失败段（indexes 为空表示全部失败段），其余已完成的图保留不动。
     */
    public GenerationJobVO retry(String id, List<Integer> indexes, Boolean newSeed) {
        synchronized (lock) {
            JobEntry entry = require(id);
            if (isActive(entry.job)) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "任务还在运行，请等结束或先取消");
            }
            List<GenerationItemVO> targets = new ArrayList<>();
            for (GenerationItemVO item : entry.job.getItems()) {
                if (indexes != null && !indexes.isEmpty()) {
                    if (indexes.contains(item.getIndex())) {
                        targets.add(item);
                    }
                } else if ("failed".equals(item.getStatus())) {
                    targets.add(item);
                }
            }
            if (targets.isEmpty()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "没有需要重试的段落");
            }
            for (GenerationItemVO item : targets) {
                item.setStatus("pending");
                item.setError(null);
                item.setPromptId(null);
                if (Boolean.FALSE.equals(newSeed)) {
                    // 保留原种子，便于复现
                } else {
                    item.setSeed(null);
                }
            }
            entry.cancelRequested = false;
            entry.job.setStatus("queued");
            entry.job.setMessage("已重新排队，等待重试 " + targets.size() + " 段");
            entry.job.setFinishedAt(0);
            recomputeCounts(entry.job);
            if (!queue.contains(id)) {
                queue.addLast(id);
            }
            persist();
            lock.notifyAll();
            log.info("重试任务：{}，段数={}", id, targets.size());
            return snapshot(entry);
        }
    }

    /**
     * 找回：对失败但提交过 ComfyUI 的段，重新查历史记录并下载产物。
     * 生成结束时也会自动跑一次，覆盖「下载失败 / 轮询超时但其实已经出图」的情况。
     */
    public GenerationJobVO reconcile(String id) {
        JobEntry entry;
        synchronized (lock) {
            entry = require(id);
        }
        int recovered = reconcileEntry(entry);
        synchronized (lock) {
            if (recovered > 0) {
                finish(entry);
                // finish 会重写 message，所以放在后面覆盖，用户才能看到「找回了几张」
                entry.job.setMessage("已找回 " + recovered + " 张丢失的图");
            }
            persist();
            return snapshot(entry);
        }
    }

    /** 清理已结束的任务记录（排队 / 运行中的保留） */
    public void clearFinished() {
        synchronized (lock) {
            jobs.entrySet().removeIf(item -> !isActive(item.getValue().job));
            persist();
        }
    }

    // ==================================================================
    // 「再来一张」：按媒体文件里保存的参数重新提交
    // ==================================================================

    public GenerationJobVO replay(ReplayRequest replay) {
        Map<String, Object> meta = mediaLibraryService.meta(replay.getKind(), replay.getName());
        if (meta == null || meta.isEmpty() || isBlank(meta.get("prompt"))) {
            throw new BusinessException(ResultCode.NOT_FOUND, "这张图没有保存生成参数，无法直接再来一张");
        }
        GenerateRequest request = new GenerateRequest();
        request.setText(String.valueOf(meta.get("prompt")));
        request.setSegments(1);
        request.setMode(text(meta.get("mode"), "image"));
        request.setWorkflow(text(meta.get("workflowId"), null));
        request.setWidth(intOf(meta.get("width"), 0));
        request.setHeight(intOf(meta.get("height"), 0));
        request.setFrames(intOf(meta.get("frames"), 0));
        request.setDenoise(doubleOf(meta.get("denoise"), 0.6));
        request.setRefImage(text(meta.get("refImage"), null));
        request.setRefWidth(meta.get("refWidth") == null ? null : intOf(meta.get("refWidth"), 0));
        request.setRefHeight(meta.get("refHeight") == null ? null : intOf(meta.get("refHeight"), 0));
        request.setNegativeText(text(meta.get("negative"), null));
        request.setProjectName(text(meta.get("projectName"), null));
        request.setFaceSwap(Boolean.TRUE.equals(meta.get("faceSwap")) || "true".equals(String.valueOf(meta.get("faceSwap"))));
        if (meta.get("characterPrompts") instanceof List<?> list) {
            List<String> prompts = new ArrayList<>();
            for (Object value : list) {
                prompts.add(String.valueOf(value));
            }
            request.setCharacterPrompts(prompts);
        }
        // 默认换种子，否则同样参数 + 同样种子出来的是一模一样的图
        request.setSeed(Boolean.FALSE.equals(replay.getNewSeed()) ? longOf(meta.get("seed")) : null);
        log.info("再来一张：{} / {}，新种子={}", replay.getKind(), replay.getName(), request.getSeed() == null);
        return submit(request);
    }

    // ==================================================================
    // 执行
    // ==================================================================

    private void workerLoop() {
        if (recoverOnStart) {
            recoverOnStart = false;
            autoRecoverInterrupted();
        }
        while (running) {
            String id;
            synchronized (lock) {
                id = queue.pollFirst();
                if (id == null) {
                    try {
                        lock.wait(1000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    continue;
                }
            }
            JobEntry entry;
            synchronized (lock) {
                entry = jobs.get(id);
            }
            if (entry == null) {
                continue;
            }
            if (entry.cancelRequested) {
                synchronized (lock) {
                    failPending(entry, "已取消");
                    finish(entry);
                    persist();
                }
                continue;
            }
            try {
                runJob(entry);
            } catch (Exception e) {
                log.warn("任务执行异常：{}，原因：{}", id, e.getMessage());
                synchronized (lock) {
                    failPending(entry, friendly(e));
                    finish(entry);
                    persist();
                }
            }
        }
    }

    private void runJob(JobEntry entry) {
        GenerateRequest request = entry.request;
        ComfyUIClient.ComfyStatus status = comfyUIClient.probe();
        synchronized (lock) {
            entry.job.setStatus("running");
            entry.job.setMessage(null);
            runningJobId = entry.job.getId();
            persist();
        }
        if (!status.available()) {
            synchronized (lock) {
                failPending(entry, status.error());
                finish(entry);
                persist();
            }
            return;
        }

        // 重新解析工作流 / 模型：任务可能来自重启前的记录，不能依赖提交时的内存对象
        Ctx ctx;
        try {
            ctx = prepare(entry, status);
        } catch (Exception e) {
            synchronized (lock) {
                failPending(entry, friendly(e));
                finish(entry);
                persist();
            }
            return;
        }

        for (GenerationItemVO item : entry.job.getItems()) {
            if (!"pending".equals(item.getStatus()) && !"running".equals(item.getStatus())) {
                continue;
            }
            if (entry.cancelRequested) {
                synchronized (lock) {
                    failPending(entry, "已取消");
                    finish(entry);
                    persist();
                }
                return;
            }
            runItem(entry, ctx, item);
        }

        int recovered = 0;
        if (!entry.cancelRequested) {
            // 自动对账：把「已经生成但没下载下来」的图补回媒体库
            recovered = reconcileEntry(entry);
        }
        synchronized (lock) {
            finish(entry);
            if (recovered > 0) {
                String suffix = "（其中 " + recovered + " 张是自动找回的）";
                entry.job.setMessage((entry.job.getMessage() == null ? "" : entry.job.getMessage()) + suffix);
            }
            persist();
        }
        log.info("任务结束：{}，状态={}，成功={}，失败={}", entry.job.getId(), entry.job.getStatus(),
                entry.job.getCompleted(), entry.job.getFailed());
    }

    private record Ctx(String mode, String model, ComfyWorkflowService.Prepared prepared,
                       ComfyUIClient.ComfyStatus status, String refImage) {
    }

    /** 解析本次任务要用的工作流 / 模型 */
    private Ctx prepare(JobEntry entry, ComfyUIClient.ComfyStatus status) {
        GenerateRequest request = entry.request;
        String refImage = firstNonBlank(request.getRefImage(), request.getImageName());
        if (request.getWorkflow() != null && !request.getWorkflow().isBlank()) {
            ComfyWorkflowService.Prepared prepared = workflowService.load(request.getWorkflow());
            return new Ctx(prepared.kind(), null, prepared, status, refImage);
        }
        String mode = workflowService.resolveKind(request.getMode(), request.getText());
        String model = "video".equals(mode)
                ? workflowFactory.resolveVideoModel(status)
                : workflowFactory.resolveImageModel(status);
        if (model == null) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "video".equals(mode)
                    ? "本机 ComfyUI 没有视频模型（LTXV），请先安装后再生成视频"
                    : "本机 ComfyUI 没有可用的图片模型（Z-Image / SD），请先安装后再生成图片");
        }
        return new Ctx(mode, model, null, status, refImage);
    }

    private void runItem(JobEntry entry, Ctx ctx, GenerationItemVO item) {
        GenerateRequest request = entry.request;
        boolean video = "video".equals(ctx.mode());
        long timeout = video ? properties.getVideoTimeoutMs() : imageTimeout(request);

        item.setStatus("running");
        item.setError(null);
        long seed = item.getSeed() != null ? item.getSeed()
                : (request.getSeed() != null ? request.getSeed()
                : ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE));
        item.setSeed(seed);
        synchronized (lock) {
            persist();
        }

        try {
            if (entry.cancelRequested) {
                throw new BusinessException(ResultCode.REMOTE_ERROR, "已取消");
            }
            Map<String, Object> workflow = buildWorkflow(entry, ctx, item, seed);
            String promptId = comfyUIClient.submit(workflow);
            item.setPromptId(promptId);
            entry.currentPromptId = promptId;
            synchronized (lock) {
                persist();
            }

            List<ComfyUIClient.OutputFile> files = comfyUIClient.waitOutputs(promptId, timeout);
            // 取消时如果这张已经跑完，仍然保存下来：界面上承诺的是「当前这张结束后停止」
            saveOutput(entry, item, files.get(0), seed, video);
            log.info("生成完成：任务={}，第 {} 段，文件={}", entry.job.getId(), item.getIndex(), item.getName());
        } catch (Exception e) {
            item.setStatus("failed");
            item.setError(entry.cancelRequested ? "已取消" : friendly(e));
            log.warn("生成失败：任务={}，第 {} 段，原因：{}", entry.job.getId(), item.getIndex(), e.getMessage());
        } finally {
            entry.currentPromptId = null;
            synchronized (lock) {
                recomputeCounts(entry.job);
                persist();
            }
        }
    }

    private Map<String, Object> buildWorkflow(JobEntry entry, Ctx ctx, GenerationItemVO item, long seed) {
        GenerateRequest request = entry.request;
        boolean video = "video".equals(ctx.mode());
        // 保脸模式：参考图只提供脸，构图交给提示词，所以不做图生图（否则构图会被参考图锁死）
        boolean faceSwap = request.isFaceSwap() && !video;
        // 只有内置流程才自动选择 Qwen；用户明确选择的工作流必须继续执行，并在保存前接入 ReActor
        if (faceSwap && ctx.prepared() == null) {
            ComfyUIClient.QwenEditModels qwen = comfyUIClient.qwenEditModels();
            String faceImage = firstNonBlank(request.getRefImage(), request.getImageName());
            if (qwen != null && faceImage != null) {
                // 第二阶段：检脸 + 局部重绘。全身体裁里脸只有几十像素，光靠一次生成保不住；
                // 装了自研换脸节点时直接换成真换脸，比二次采样准得多
                return workflowFactory.qwenEditWorkflow(qwen, faceImage, item.getText(), request.getNegativeText(),
                        imageWidth(request), imageHeight(request), seed, request.getCharacterPrompts(),
                        comfyUIClient.faceDetectorModel(), comfyUIClient.faceSwapAvailable());
            }
        }
        Map<String, Object> graph;
        if (ctx.prepared() != null) {
            // 用户选择的 ComfyUI 工作流：注入提示词、负面词、尺寸、种子后直接执行
            boolean preparedVideo = "video".equals(ctx.prepared().kind());
            // 双人同框时两人的外貌要并进提示词，否则导入的工作流拿不到角色信息
            String preparedText = workflowFactory.dualPrompt(item.getText(), request.getCharacterPrompts());
            graph = workflowService.instantiate(ctx.prepared(), preparedText, request.getNegativeText(),
                    imageWidth(request), imageHeight(request),
                    preparedVideo ? videoFrames(request) : 0, seed, ctx.refImage(), request.getDenoise());
        } else if (ctx.refImage() != null && !faceSwap) {
            if (video) {
                return workflowFactory.videoFromImageWorkflow(ctx.model(), workflowFactory.resolveVideoClip(ctx.status()),
                        ctx.refImage(), item.getText(), request.getNegativeText(), videoWidth(request), videoHeight(request),
                        videoFrames(request), VIDEO_FPS, seed, request.getDenoise());
            }
            graph = workflowFactory.imageToImageWorkflow(ctx.model(), workflowFactory.resolveImageClip(ctx.status()),
                    workflowFactory.resolveImageVae(ctx.status()), ctx.refImage(), item.getText(), request.getNegativeText(),
                    imageWidth(request), imageHeight(request),
                    request.getRefWidth() == null ? 0 : request.getRefWidth(),
                    request.getRefHeight() == null ? 0 : request.getRefHeight(),
                    seed, request.getDenoise(), request.getCharacterPrompts());
        } else {
            graph = video
                    ? workflowFactory.videoWorkflow(ctx.model(), workflowFactory.resolveVideoClip(ctx.status()),
                    item.getText(), request.getNegativeText(), videoWidth(request), videoHeight(request), videoFrames(request), VIDEO_FPS, seed)
                    : workflowFactory.imageWorkflow(ctx.model(), workflowFactory.resolveImageClip(ctx.status()),
                    workflowFactory.resolveImageVae(ctx.status()), item.getText(), request.getNegativeText(),
                    imageWidth(request), imageHeight(request), seed, request.getCharacterPrompts());
        }
        return faceSwap ? withFaceSwap(graph, request) : graph;
    }

    /** 在生成图的保存前插入 ReActor 换脸，参考图只作为人脸来源 */
    private Map<String, Object> withFaceSwap(Map<String, Object> graph, GenerateRequest request) {
        String faceImage = firstNonBlank(request.getRefImage(), request.getImageName());
        if (faceImage == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "保脸模式需要先上传一张脸部参考图");
        }
        ComfyUIClient.FaceSwapNode reactor = comfyUIClient.faceSwapTemplate();
        if (reactor == null) {
            throw new BusinessException(ResultCode.REMOTE_ERROR,
                    "本机 ComfyUI 没有 ReActor 换脸节点：把 ComfyUI-ReActor 放进 custom_nodes 并重启 ComfyUI 后再试");
        }
        return workflowFactory.withFaceSwap(graph, faceImage, reactor);
    }

    /** 下载产物并写入媒体库，同时把这次的生成参数存成 <文件名>.meta.json */
    private void saveOutput(JobEntry entry, GenerationItemVO item, ComfyUIClient.OutputFile file,
                            long seed, boolean video) {
        GenerateRequest request = entry.request;
        byte[] content = comfyUIClient.download(file);
        // 工作流产出的类型以文件扩展名为准（SaveWEBM 等视频节点也能正确识别）
        String kind = kindOf(file.filename(), video);

        String prefix = request.getProjectName() != null && !request.getProjectName().trim().isEmpty()
                ? request.getProjectName().trim() + "_"
                : "";
        String name = prefix + "gen-" + entry.job.getId() + "-" + item.getIndex() + extensionOf(file.filename(), kind);

        String saved = mediaLibraryService.save(kind, name, content, item.getText(), request.getNegativeText(),
                metaOf(entry, item, seed, kind));
        if (saved == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "写入媒体库失败，请检查磁盘空间");
        }
        item.setKind(kind);
        item.setName(saved);
        // 单张生成完成即对外暴露可访问地址，前端轮询可立刻渲染
        item.setFileUrl("/api/media/library/file?kind=" + kind
                + "&name=" + URLEncoder.encode(saved, StandardCharsets.UTF_8));
        item.setSize(content.length);
        item.setStatus("done");
        item.setError(null);
    }

    /** 这次生成用到的全部参数，「再来一张 / 重试」都靠它，不依赖前端还留着状态 */
    private Map<String, Object> metaOf(JobEntry entry, GenerationItemVO item, long seed, String kind) {
        GenerateRequest request = entry.request;
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("jobId", entry.job.getId());
        meta.put("index", item.getIndex());
        meta.put("mode", kind);
        meta.put("workflowId", entry.job.getWorkflowId());
        meta.put("workflowName", entry.job.getWorkflow());
        meta.put("prompt", item.getText());
        meta.put("negative", request.getNegativeText());
        meta.put("width", "video".equals(kind) ? videoWidth(request) : imageWidth(request));
        meta.put("height", "video".equals(kind) ? videoHeight(request) : imageHeight(request));
        meta.put("frames", "video".equals(kind) ? videoFrames(request) : 0);
        meta.put("seed", seed);
        meta.put("denoise", request.getDenoise());
        meta.put("refImage", firstNonBlank(request.getRefImage(), request.getImageName()));
        meta.put("refWidth", request.getRefWidth());
        meta.put("refHeight", request.getRefHeight());
        meta.put("faceSwap", request.isFaceSwap());
        meta.put("characterPrompts", request.getCharacterPrompts());
        meta.put("projectName", request.getProjectName());
        meta.put("promptId", item.getPromptId());
        meta.put("createdAt", System.currentTimeMillis());
        return meta;
    }

    /**
     * 对账：失败段如果提交过 ComfyUI，就去历史记录里找产物并补下载。
     * ComfyUI 实际跑完但后端轮询/下载失败时，这一步能把图救回来。
     */
    private int reconcileEntry(JobEntry entry) {
        int recovered = 0;
        for (GenerationItemVO item : entry.job.getItems()) {
            if (!"failed".equals(item.getStatus()) || item.getPromptId() == null || item.getName() != null) {
                continue;
            }
            try {
                List<ComfyUIClient.OutputFile> files = comfyUIClient.historyOutputs(item.getPromptId());
                if (files.isEmpty()) {
                    continue;
                }
                long seed = item.getSeed() != null ? item.getSeed() : 0L;
                boolean video = "video".equals(entry.job.getMode());
                saveOutput(entry, item, files.get(0), seed, video);
                recovered++;
                log.info("找回丢失的产物：任务={}，第 {} 段，文件={}", entry.job.getId(), item.getIndex(), item.getName());
            } catch (Exception e) {
                log.debug("找回产物失败：任务={}，第 {} 段，原因：{}", entry.job.getId(), item.getIndex(), e.getMessage());
            }
        }
        return recovered;
    }

    // ==================================================================
    // 状态维护 / 落盘
    // ==================================================================

    private void finish(JobEntry entry) {
        GenerationJobVO job = entry.job;
        if (job.getId() != null && job.getId().equals(runningJobId)) {
            runningJobId = null;
        }
        recomputeCounts(job);
        job.setQueuePosition(0);
        job.setFinishedAt(System.currentTimeMillis());
        if (entry.cancelRequested) {
            job.setStatus("cancelled");
            if (job.getMessage() == null || job.getMessage().isBlank()) {
                job.setMessage("已取消（完成 " + job.getCompleted() + " / " + job.getTotal() + "）");
            }
            return;
        }
        if (job.getFailed() == 0) {
            job.setStatus("done");
            job.setMessage("全部生成完成，共 " + job.getTotal() + " 个");
        } else if (job.getCompleted() == 0) {
            job.setStatus("failed");
            job.setMessage("全部生成失败，请查看每段的原因后重试");
        } else {
            job.setStatus("partial");
            job.setMessage("部分完成：" + job.getCompleted() + " 成功，" + job.getFailed() + " 失败");
        }
    }

    private void failPending(JobEntry entry, String reason) {
        for (GenerationItemVO item : entry.job.getItems()) {
            if ("pending".equals(item.getStatus()) || "running".equals(item.getStatus())) {
                item.setStatus("failed");
                item.setError(reason);
            }
        }
        recomputeCounts(entry.job);
    }

    private void recomputeCounts(GenerationJobVO job) {
        int done = 0;
        int failed = 0;
        for (GenerationItemVO item : job.getItems()) {
            if ("done".equals(item.getStatus())) {
                done++;
            } else if ("failed".equals(item.getStatus())) {
                failed++;
            }
        }
        job.setCompleted(done);
        job.setFailed(failed);
    }

    private void persist() {
        List<GenerationJobStore.PersistedJob> stored = new ArrayList<>();
        for (JobEntry entry : jobs.values()) {
            GenerationJobStore.PersistedJob item = new GenerationJobStore.PersistedJob();
            item.setJob(entry.job);
            item.setRequest(entry.request);
            stored.add(item);
        }
        jobStore.save(GenerationJobStore.limit(stored, Math.max(5, properties.getMaxJobs())));
    }

    /** 只保留最近的任务记录，正在运行 / 排队的不能被挤掉 */
    private void trimJobs() {
        int max = Math.max(5, properties.getMaxJobs());
        if (jobs.size() <= max) {
            return;
        }
        List<String> removable = new ArrayList<>();
        for (JobEntry entry : jobs.values()) {
            if (!isActive(entry.job)) {
                removable.add(entry.job.getId());
            }
        }
        for (String id : removable) {
            if (jobs.size() <= max) {
                break;
            }
            jobs.remove(id);
        }
    }

    /** 启动时恢复历史任务；没跑完的标记为中断，并尝试自动找回已产出的图 */
    private void recoverPersisted() {
        List<GenerationJobStore.PersistedJob> stored = jobStore.load();
        if (stored.isEmpty()) {
            return;
        }
        synchronized (lock) {
            for (GenerationJobStore.PersistedJob persisted : stored) {
                GenerationJobVO job = persisted.getJob();
                if (job == null || job.getId() == null) {
                    continue;
                }
                if (GenerationJobStore.isActive(job)) {
                    job.setStatus("failed");
                    job.setFinishedAt(System.currentTimeMillis());
                    job.setMessage("服务重启导致任务中断；已生成的图可以点「找回丢失的图」补回");
                    for (GenerationItemVO item : job.getItems()) {
                        if ("pending".equals(item.getStatus()) || "running".equals(item.getStatus())) {
                            item.setStatus("failed");
                            item.setError("服务重启导致中断");
                        }
                    }
                    recoverOnStart = true;
                }
                recomputeCounts(job);
                job.setQueuePosition(0);
                jobs.put(job.getId(), new JobEntry(job, sanitize(persisted.getRequest(), job)));
            }
        }
    }

    /** 老版本记录可能没有 request，补一个只含文本的最小请求 */
    private GenerateRequest sanitize(GenerateRequest request, GenerationJobVO job) {
        if (request != null) {
            return request;
        }
        GenerateRequest fallback = new GenerateRequest();
        fallback.setText(job.getItems().isEmpty() ? "" : job.getItems().get(0).getText());
        fallback.setSegments(1);
        fallback.setMode(job.getMode());
        fallback.setWorkflow(job.getWorkflowId());
        return fallback;
    }

    private void autoRecoverInterrupted() {
        List<JobEntry> targets = new ArrayList<>();
        synchronized (lock) {
            for (JobEntry entry : jobs.values()) {
                if ("failed".equals(entry.job.getStatus()) || "partial".equals(entry.job.getStatus())) {
                    targets.add(entry);
                }
            }
        }
        for (JobEntry entry : targets) {
            int recovered = reconcileEntry(entry);
            if (recovered > 0) {
                synchronized (lock) {
                    finish(entry);
                    if ("done".equals(entry.job.getStatus())) {
                        entry.job.setMessage("已自动找回 " + recovered + " 张中断前生成的图");
                    }
                    persist();
                }
            }
        }
    }

    private JobEntry require(String id) {
        JobEntry entry = jobs.get(id);
        if (entry == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "任务不存在或已过期");
        }
        return entry;
    }

    private boolean isActive(GenerationJobVO job) {
        return job != null && ("queued".equals(job.getStatus()) || "running".equals(job.getStatus()));
    }

    private GenerationJobVO snapshot(JobEntry entry) {
        GenerationJobVO job = entry.job;
        GenerationJobVO copy = new GenerationJobVO();
        copy.setId(job.getId());
        copy.setMode(job.getMode());
        copy.setWorkflow(job.getWorkflow());
        copy.setWorkflowId(job.getWorkflowId());
        copy.setStatus(job.getStatus());
        copy.setTotal(job.getTotal());
        copy.setCompleted(job.getCompleted());
        copy.setFailed(job.getFailed());
        copy.setMessage(job.getMessage());
        copy.setCreatedAt(job.getCreatedAt());
        copy.setFinishedAt(job.getFinishedAt());
        if ("queued".equals(job.getStatus())) {
            // queuePosition 表示前面还有几个任务；0 表示下一个就是它
            int position = runningJobId == null ? 0 : 1;
            int index = 0;
            for (String id : queue) {
                if (id.equals(job.getId())) {
                    position += index;
                    break;
                }
                index++;
            }
            copy.setQueuePosition(position);
        } else {
            copy.setQueuePosition(0);
        }
        List<GenerationItemVO> items = new ArrayList<>();
        for (GenerationItemVO item : job.getItems()) {
            GenerationItemVO itemCopy = new GenerationItemVO();
            itemCopy.setIndex(item.getIndex());
            itemCopy.setText(item.getText());
            itemCopy.setStatus(item.getStatus());
            itemCopy.setKind(item.getKind());
            itemCopy.setName(item.getName());
            itemCopy.setFileUrl(item.getFileUrl());
            itemCopy.setSize(item.getSize());
            itemCopy.setError(item.getError());
            itemCopy.setSeed(item.getSeed());
            itemCopy.setPromptId(item.getPromptId());
            itemCopy.setRecoverable("failed".equals(item.getStatus()) && item.getPromptId() != null);
            items.add(itemCopy);
        }
        copy.setItems(items);
        return copy;
    }

    // ==================================================================
    // 参数归一化
    // ==================================================================

    private int imageWidth(GenerateRequest request) {
        int width = request.getWidth() > 0 ? request.getWidth() : DEFAULT_IMAGE_SIZE;
        return clamp(width, 256, 1536) / 8 * 8;
    }

    /**
     * 出图等待时长。
     * <p>
     * Qwen-Image-Edit 在 8G 显存上每一步都要把 20G 的模型重新搬进显存，
     * 832×1216 大约 7 分钟、1024×1536 要 10 分钟以上，固定 300 秒必然被误判成超时。
     * 这里按像素数放大：每百万像素 420 秒 + 120 秒固定开销，
     * 且不低于配置项 novel.generate.image-timeout-ms。
     */
    private long imageTimeout(GenerateRequest request) {
        double megapixels = Math.max(0.25, (double) imageWidth(request) * imageHeight(request) / 1_000_000.0);
        long scaled = (long) (120_000 + megapixels * 420_000);
        return Math.max(properties.getImageTimeoutMs(), scaled);
    }

    private int imageHeight(GenerateRequest request) {
        int height = request.getHeight() > 0 ? request.getHeight() : DEFAULT_IMAGE_SIZE;
        return clamp(height, 256, 1536) / 8 * 8;
    }

    private int videoWidth(GenerateRequest request) {
        int width = request.getWidth() > 0 ? request.getWidth() : DEFAULT_VIDEO_WIDTH;
        return clamp(width, 256, 1280) / 32 * 32;
    }

    private int videoHeight(GenerateRequest request) {
        int height = request.getHeight() > 0 ? request.getHeight() : DEFAULT_VIDEO_HEIGHT;
        return clamp(height, 256, 1280) / 32 * 32;
    }

    private int videoFrames(GenerateRequest request) {
        int frames = request.getFrames() > 0 ? request.getFrames() : DEFAULT_VIDEO_FRAMES;
        frames = clamp(frames, 9, 121);
        return frames - (frames - 1) % 8;
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private String extensionOf(String filename, String kind) {
        int dot = filename == null ? -1 : filename.lastIndexOf('.');
        if (dot >= 0 && dot < filename.length() - 1) {
            return filename.substring(dot).toLowerCase(Locale.ROOT);
        }
        return "video".equals(kind) ? ".mp4" : ".png";
    }

    /** 按产物扩展名判断媒体类型，避免视频工作流产出 webp / 动图时被误存成图片 */
    private String kindOf(String filename, boolean fallbackVideo) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".mkv")
                || lower.endsWith(".mov") || lower.endsWith(".gif") || lower.endsWith(".webp")) {
            return "video";
        }
        if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".avif")) {
            return "image";
        }
        return fallbackVideo ? "video" : "image";
    }

    private String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        if (second != null && !second.isBlank()) {
            return second.trim();
        }
        return null;
    }

    private String friendly(Exception e) {
        if (e.getMessage() == null || e.getMessage().isBlank()) {
            return e.getClass().getSimpleName();
        }
        return e.getMessage();
    }

    private boolean isBlank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }

    private String text(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private int intOf(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private long longOf(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return value == null ? 0L : Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private double doubleOf(Object value, double fallback) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return value == null ? fallback : Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
