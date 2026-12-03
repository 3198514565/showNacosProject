package com.shownacos.novel.generate.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.generate.config.GenerateProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 本机 ComfyUI 的轻量客户端：探活、提交工作流、轮询结果、下载产物。
 */
@Slf4j
@Service
public class ComfyUIClient {

    private final GenerateProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    /** 节点定义缓存：界面格式工作流把参数存在 widgets_values 里，需要节点定义才能还原成输入名 */
    private volatile JsonNode objectInfoCache;
    private volatile long objectInfoFetchedAt;

    /** 轮询期间允许的连续失败次数（ComfyUI 忙时容易超时） */
    private static final int MAX_POLL_FAILURES = 5;

    /** 产物下载重试次数 */
    private static final int DOWNLOAD_ATTEMPTS = 3;

    public ComfyUIClient(GenerateProperties properties) {
        this.properties = properties;
    }

    /** 全部节点定义（ComfyUI /object_info），缓存 5 分钟，用于还原界面格式工作流的参数 */
    public JsonNode objectInfo() {
        if (isObjectInfoFresh()) {
            return objectInfoCache;
        }
        synchronized (this) {
            if (!isObjectInfoFresh()) {
                JsonNode node = getJson("/object_info");
                objectInfoCache = node;
                objectInfoFetchedAt = System.currentTimeMillis();
            }
            return objectInfoCache;
        }
    }

    private boolean isObjectInfoFresh() {
        return objectInfoCache != null && System.currentTimeMillis() - objectInfoFetchedAt < 5 * 60 * 1000L;
    }

    /**
     * 本机是否装了换脸节点（ReActor）。
     * 换脸让「参考图的脸 + 文字描述的图」解耦：脸由参考图决定，构图由提示词决定。
     */
    public boolean hasFaceSwapNode() {
        try {
            return findFaceSwapClass(objectInfo()) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 读取 ReActor 节点定义并生成模板：图片输入留给调用方连线，
     * 其余必填项用 ComfyUI 自己声明的默认值，兼容不同版本的 ReActor。
     */
    public FaceSwapNode faceSwapTemplate() {
        JsonNode info;
        try {
            info = objectInfo();
        } catch (Exception e) {
            return null;
        }
        String classType = findFaceSwapClass(info);
        if (classType == null) {
            return null;
        }
        JsonNode required = info.path(classType).path("input").path("required");
        Map<String, Object> inputs = new java.util.LinkedHashMap<>();
        Iterator<String> names = required.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            // 两张图片由调用方连线，这里跳过
            if ("input_image".equals(name) || "source_image".equals(name)) {
                continue;
            }
            Object value = defaultValue(required.get(name), name);
            if (value != null) {
                inputs.put(name, value);
            }
        }
        return new FaceSwapNode(classType, inputs);
    }

    /**
     * 本机是否具备 Qwen-Image-Edit。
     * 这套模型专门做「参考图 + 文字指令 → 同一个人物的新画面」，
     * 保脸效果比换脸插件自然，也不需要往 custom_nodes 里装任何东西。
     * 缺任何一件（模型或节点）都返回 null，由调用方决定怎么提示。
     */
    public QwenEditModels qwenEditModels() {
        JsonNode info;
        try {
            info = objectInfo();
        } catch (Exception e) {
            return null;
        }
        if (!info.has("TextEncodeQwenImageEditPlus") || !info.has("ModelSamplingAuraFlow")) {
            return null;
        }
        String unet = pick(options(info, "UNETLoader", "unet_name"), "qwen_image_edit");
        String clip = pick(options(info, "CLIPLoader", "clip_name"), "qwen_2.5_vl");
        if (unet == null || clip == null) {
            return null;
        }
        // 优先官方 qwen_image_vae；没有就退回 ae.safetensors（z_image 用的是同一个 Qwen VAE）
        String vae = pick(options(info, "VAELoader", "vae_name"), "qwen_image_vae");
        if (vae == null) {
            vae = pick(options(info, "VAELoader", "vae_name"), "ae.");
        }
        if (vae == null) {
            return null;
        }
        return new QwenEditModels(unet, clip, vae);
    }

    /**
     * 本机是否具备「人脸检测 + 局部重绘」这套节点，有就返回检测模型名。
     * 用于保脸模式的第二阶段：全身图里脸太小，先出图再单独把脸按原分辨率重画一遍。
     */
    public String faceDetectorModel() {
        JsonNode info;
        try {
            info = objectInfo();
        } catch (Exception e) {
            return null;
        }
        for (String node : List.of("LoadMediaPipeFaceLandmarker", "MediaPipeFaceLandmarker",
                "MediaPipeFaceMask", "GrowMask", "VAEEncode", "SetLatentNoiseMask")) {
            if (!info.has(node)) {
                return null;
            }
        }
        List<String> models = options(info, "LoadMediaPipeFaceLandmarker", "model_name");
        return models.isEmpty() ? null : models.get(0);
    }

    /** 本机是否装了自研换脸节点（custom_nodes/shownacos_faceswap） */
    public boolean faceSwapAvailable() {
        try {
            return objectInfo().has("ShowNacosFaceSwap");
        } catch (Exception e) {
            return false;
        }
    }

    /** 在候选文件里挑一个包含关键字的，优先 fp8（显存友好） */
    private String pick(List<String> candidates, String keyword) {
        String fallback = null;
        for (String value : candidates) {
            String lower = value.toLowerCase(Locale.ROOT);
            if (!lower.contains(keyword.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (lower.contains("fp8")) {
                return value;
            }
            if (fallback == null) {
                fallback = value;
            }
        }
        return fallback;
    }

    private String findFaceSwapClass(JsonNode info) {
        if (info == null || !info.isObject()) {
            return null;
        }
        for (String candidate : List.of("ReActorFaceSwap", "ReActorFaceSwapOpt")) {
            if (info.has(candidate) && info.get(candidate).isObject()) {
                return candidate;
            }
        }
        // 不同分支的节点名略有差异，兜底做一次模糊匹配
        Iterator<String> names = info.fieldNames();
        while (names.hasNext()) {
            String name = names.next();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("reactor") && lower.contains("faceswap")) {
                return name;
            }
        }
        return null;
    }

    /** 从节点定义里取默认值；连线型输入（IMAGE / MASK / LATENT）不填 */
    private Object defaultValue(JsonNode spec, String name) {
        if (spec == null || !spec.isArray() || spec.isEmpty()) {
            return null;
        }
        JsonNode typeNode = spec.get(0);
        JsonNode options = spec.size() > 1 ? spec.get(1) : null;
        if (typeNode.isArray()) {
            // 下拉框：[[可选项...], {...}]
            return typeNode.isEmpty() ? null : typeNode.get(0).asText();
        }
        String type = typeNode.asText();
        switch (type) {
            case "INT":
                return options != null && options.has("default") ? options.get("default").asInt() : 0;
            case "FLOAT":
                return options != null && options.has("default") ? options.get("default").asDouble() : 0.0;
            case "BOOLEAN":
                if ("enabled".equals(name)) {
                    return true;
                }
                return options != null && options.has("default") ? options.get("default").asBoolean() : false;
            case "STRING":
                return options != null && options.has("default") ? options.get("default").asText() : "";
            case "COMBO":
                if (options != null && options.path("options").isArray() && !options.path("options").isEmpty()) {
                    return options.path("options").get(0).asText();
                }
                return null;
            default:
                return null;
        }
    }

    /** ComfyUI 上的一个产物文件 */
    public record OutputFile(String filename, String subfolder, String type) {
    }

    /** 换脸节点模板：class_type + 除两张图片外的默认输入 */
    public record FaceSwapNode(String classType, Map<String, Object> inputs) {
    }

    /** Qwen-Image-Edit 三件套：扩散模型、文本编码器、VAE */
    public record QwenEditModels(String unet, String clip, String vae) {
    }

    /** ComfyUI 探活结果与已安装模型清单 */
    public record ComfyStatus(boolean available, String version, List<String> checkpoints,
                              List<String> unets, List<String> clips, List<String> vaes,
                              String error) {
    }

    /** 探活 + 读取模型清单，ComfyUI 未启动时不抛异常，交由调用方给出提示 */
    public ComfyStatus probe() {
        try {
            JsonNode stats = getJson("/system_stats");
            String version = stats.path("system").path("comfyui_version").asText("");
            return new ComfyStatus(true, version,
                    options(getJson("/object_info/CheckpointLoaderSimple"), "CheckpointLoaderSimple", "ckpt_name"),
                    options(getJson("/object_info/UNETLoader"), "UNETLoader", "unet_name"),
                    options(getJson("/object_info/CLIPLoader"), "CLIPLoader", "clip_name"),
                    options(getJson("/object_info/VAELoader"), "VAELoader", "vae_name"),
                    null);
        } catch (Exception e) {
            return new ComfyStatus(false, null, List.of(), List.of(), List.of(), List.of(),
                    "无法连接本机 ComfyUI（" + properties.getComfyUrl() + "），请确认 ComfyUI 已启动");
        }
    }

    /** 提交工作流，返回 ComfyUI 的 prompt_id */
    public String submit(Object workflow) {
        ObjectNode body = objectMapper.createObjectNode();
        body.set("prompt", objectMapper.valueToTree(workflow));
        body.put("client_id", UUID.randomUUID().toString());
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(uri("/prompt"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "提交生成任务失败：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.REMOTE_ERROR, "提交生成任务被中断");
        }
        if (response.statusCode() != 200) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "ComfyUI 拒绝了工作流：" + describeBody(response.body()));
        }
        try {
            String promptId = objectMapper.readTree(response.body()).path("prompt_id").asText("");
            if (promptId.isBlank()) {
                throw new BusinessException(ResultCode.REMOTE_ERROR, "ComfyUI 未返回任务号：" + describeBody(response.body()));
            }
            return promptId;
        } catch (IOException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "解析 ComfyUI 返回失败：" + e.getMessage());
        }
    }

    /** 轮询直到产出文件；失败或超时抛业务异常 */
    public List<OutputFile> waitOutputs(String promptId, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int failures = 0;
        while (System.currentTimeMillis() < deadline) {
            JsonNode entry;
            try {
                JsonNode history = getJson("/history/" + promptId);
                entry = history.path(promptId);
                failures = 0;
            } catch (Exception e) {
                // ComfyUI 正忙时偶发请求超时，不能因此把整段判失败：连续多次失败才放弃
                if (++failures >= MAX_POLL_FAILURES) {
                    throw e;
                }
                log.warn("轮询 ComfyUI 暂时失败（第 {} 次），继续等待：{}", failures, e.getMessage());
                sleep();
                continue;
            }
            if (!entry.isMissingNode() && !entry.isNull() && entry.isObject()) {
                JsonNode status = entry.path("status");
                if ("error".equalsIgnoreCase(status.path("status_str").asText())) {
                    throw new BusinessException(ResultCode.REMOTE_ERROR,
                            "ComfyUI 生成失败：" + executionError(status));
                }
                List<OutputFile> files = extractFiles(entry.path("outputs"));
                if (!files.isEmpty()) {
                    return files;
                }
                if (status.path("completed").asBoolean(false)) {
                    throw new BusinessException(ResultCode.REMOTE_ERROR, "ComfyUI 执行完成但没有产出文件");
                }
            }
            sleep();
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR,
                "生成超时（" + Math.round(timeoutMs / 1000.0) + " 秒），可降低分辨率 / 帧数后重试");
    }

    /**
     * 读取 ComfyUI input 目录里某张图的实际尺寸。
     * 图生图要做「等比缩放 + 补边」，必须知道参考图的原始宽高比，
     * 光靠目标尺寸是算不出补边量的。
     */
    public int[] imageSize(String filename) {
        if (filename == null || filename.isBlank()) {
            return null;
        }
        try {
            byte[] bytes = download(new OutputFile(filename, "", "input"));
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                return null;
            }
            return new int[]{image.getWidth(), image.getHeight()};
        } catch (Exception e) {
            // 读不到就当不知道，调用方会退回「直接铺满」的旧行为
            return null;
        }
    }

    /** 下载产物文件（type=output 时来自 ComfyUI 输出目录） */
    public byte[] download(OutputFile file) {
        String url = "/view?filename=" + encode(file.filename())
                + "&subfolder=" + encode(file.subfolder() == null ? "" : file.subfolder())
                + "&type=" + encode(file.type() == null ? "output" : file.type());
        String lastError = "未知错误";
        // 本机连接偶尔会被重置（ComfyUI 侧 WinError 64），一次失败就丢图不值得，重试几次
        for (int attempt = 1; attempt <= DOWNLOAD_ATTEMPTS; attempt++) {
            try {
                HttpResponse<byte[]> response = http.send(HttpRequest.newBuilder(uri(url))
                        .timeout(Duration.ofSeconds(60))
                        .GET()
                        .build(), HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() == 200 && response.body().length > 0) {
                    return response.body();
                }
                lastError = "HTTP " + response.statusCode() + "，内容长度 " + response.body().length;
            } catch (IOException e) {
                lastError = e.getMessage();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException(ResultCode.REMOTE_ERROR, "读取生成结果被中断");
            }
            if (attempt < DOWNLOAD_ATTEMPTS) {
                log.warn("下载产物失败，准备重试（{}/{}）：{}，原因：{}", attempt, DOWNLOAD_ATTEMPTS,
                        file.filename(), lastError);
                sleep();
            }
        }
        throw new BusinessException(ResultCode.REMOTE_ERROR, "读取生成结果失败：" + lastError);
    }

    /**
     * 查询某个 prompt 已经产出的文件。
     * 用于「找回」：轮询超时或下载失败时，只要 ComfyUI 历史记录里还有产物，就能补下载。
     */
    public List<OutputFile> historyOutputs(String promptId) {
        if (promptId == null || promptId.isBlank()) {
            return List.of();
        }
        try {
            JsonNode history = getJson("/history/" + promptId);
            JsonNode entry = history.path(promptId);
            if (entry.isMissingNode() || entry.isNull() || !entry.isObject()) {
                return List.of();
            }
            return extractFiles(entry.path("outputs"));
        } catch (Exception e) {
            log.debug("读取 ComfyUI 历史记录失败：{}，原因：{}", promptId, e.getMessage());
            return List.of();
        }
    }

    /**
     * 取消一个任务：先从队列里删掉（还没开始跑的情况），再中断当前执行。
     * 两个调用都是尽力而为，失败不影响后端把任务标记为已取消。
     */
    public void cancel(String promptId) {
        if (promptId != null && !promptId.isBlank()) {
            try {
                postJson("/queue", Map.of("delete", List.of(promptId)));
            } catch (Exception e) {
                log.debug("从 ComfyUI 队列删除任务失败：{}，原因：{}", promptId, e.getMessage());
            }
        }
        try {
            postJson("/interrupt", Map.of());
        } catch (Exception e) {
            log.debug("中断 ComfyUI 当前任务失败：{}", e.getMessage());
        }
    }

    /** 发送一个 JSON POST；取消队列这类管理接口用 */
    private void postJson(String path, Object body) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri(path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode());
        }
    }

    private JsonNode getJson(String path) {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri(path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json")
                    .GET()
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IOException("HTTP " + response.statusCode());
            }
            return objectMapper.readTree(response.body());
        } catch (IOException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "请求 ComfyUI 失败：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.REMOTE_ERROR, "请求 ComfyUI 被中断");
        }
    }

    private URI uri(String path) {
        String base = properties.getComfyUrl().replaceAll("/+$", "");
        return URI.create(base + path);
    }

    /** 列出 ComfyUI 用户目录下的工作流文件（界面里保存过的 JSON） */
    public List<String> listUserData(String dir) {
        JsonNode node = getJson("/userdata?dir=" + encode(dir) + "&recurse=true&split=false");
        JsonNode array = node.isArray() ? node : node.path("value");
        List<String> files = new ArrayList<>();
        if (array.isArray()) {
            for (JsonNode item : array) {
                if (item.isTextual() && item.asText().toLowerCase(Locale.ROOT).endsWith(".json")) {
                    files.add(item.asText());
                }
            }
        }
        return files;
    }

    /** 读取用户目录下的文件内容（工作流 JSON） */
    public String userData(String name) {
        String encoded = encode(name).replace("+", "%20");
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri("/userdata/" + encoded))
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new BusinessException(ResultCode.REMOTE_ERROR,
                        "读取工作流失败：" + name + "（HTTP " + response.statusCode() + "）");
            }
            return response.body();
        } catch (IOException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "读取工作流失败：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.REMOTE_ERROR, "读取工作流被中断");
        }
    }

    /** 上传图片到 ComfyUI 的 input 目录，供 img2img / img2video 工作流使用 */
    public String uploadImage(String filename, byte[] content) {
        String boundary = "----shownacos" + System.nanoTime();
        String safeName = filename == null || filename.isBlank() ? "shownacos-input.png" : filename;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Disposition: form-data; name=\"image\"; filename=\"" + safeName + "\"\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.write(content);
            out.write(("\r\n--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write("Content-Disposition: form-data; name=\"overwrite\"\r\n\r\ntrue\r\n".getBytes(StandardCharsets.UTF_8));
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri("/upload/image"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()))
                    .build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new BusinessException(ResultCode.REMOTE_ERROR,
                        "上传输入图片失败：HTTP " + response.statusCode());
            }
            JsonNode node = objectMapper.readTree(response.body());
            String name = node.path("name").asText("");
            String subfolder = node.path("subfolder").asText("");
            if (name.isBlank()) {
                throw new BusinessException(ResultCode.REMOTE_ERROR, "上传输入图片失败：ComfyUI 未返回文件名");
            }
            return subfolder.isBlank() ? name : subfolder + "/" + name;
        } catch (IOException e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "上传输入图片失败：" + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.REMOTE_ERROR, "上传输入图片被中断");
        }
    }

    /** 从 object_info 里取出某个枚举字段的可选值（兼容数组、嵌套数组与 COMBO 三种写法） */
    public List<String> options(JsonNode root, String nodeClass, String field) {
        JsonNode spec = root.path(nodeClass).path("input").path("required").path(field);
        List<String> values = new ArrayList<>();
        if (!spec.isArray() || spec.isEmpty()) {
            return values;
        }
        JsonNode first = spec.get(0);
        // 新版 ComfyUI：[[可选项...], {tooltip}]，可选项整体放在第 0 个元素里
        if (first.isArray()) {
            addAll(values, first);
            return values;
        }
        if (first.isObject() && first.path("value").isArray()) {
            addAll(values, first.path("value"));
            return values;
        }
        boolean combo = first.isTextual()
                && ("COMBO".equals(first.asText()) || first.asText().startsWith("COMFY_DYNAMICCOMBO"));
        if (combo) {
            JsonNode options = spec.size() > 1 ? spec.get(1).path("options") : null;
            if (options != null && options.isArray()) {
                for (JsonNode option : options) {
                    String value = option.isTextual() ? option.asText() : option.path("key").asText("");
                    if (!value.isBlank()) {
                        values.add(value);
                    }
                }
            }
            return values;
        }
        addAll(values, spec);
        return values;
    }

    private void addAll(List<String> values, JsonNode array) {
        for (JsonNode option : array) {
            if (option.isTextual() && !option.asText().isBlank()) {
                values.add(option.asText());
            }
        }
    }

    /** 从 outputs 节点里挑出产物文件，跳过 temp 预览 */
    private List<OutputFile> extractFiles(JsonNode outputs) {
        List<OutputFile> files = new ArrayList<>();
        Iterator<JsonNode> nodes = outputs.elements();
        while (nodes.hasNext()) {
            JsonNode node = nodes.next();
            Iterator<JsonNode> arrays = node.elements();
            while (arrays.hasNext()) {
                JsonNode array = arrays.next();
                if (!array.isArray()) {
                    continue;
                }
                for (JsonNode item : array) {
                    String filename = item.path("filename").asText("");
                    String type = item.path("type").asText("output");
                    if (filename.isBlank() || "temp".equalsIgnoreCase(type)) {
                        continue;
                    }
                    files.add(new OutputFile(filename, item.path("subfolder").asText(""), type));
                }
            }
        }
        // 视频产物优先，其次图片
        files.sort((a, b) -> Boolean.compare(isVideo(b.filename()), isVideo(a.filename())));
        return files;
    }

    private boolean isVideo(String filename) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp4") || lower.endsWith(".webm") || lower.endsWith(".mkv") || lower.endsWith(".gif");
    }

    /** 从 status.messages 里取出执行错误信息 */
    private String executionError(JsonNode status) {
        for (JsonNode message : status.path("messages")) {
            if (message.isArray() && message.size() > 1 && "execution_error".equals(message.get(0).asText())) {
                JsonNode detail = message.get(1);
                String text = detail.path("exception_message").asText("");
                String node = detail.path("node_type").asText("");
                if (!text.isBlank()) {
                    return node.isBlank() ? text.trim() : node + "：" + text.trim();
                }
            }
        }
        return "未知错误";
    }

    /** 把 ComfyUI 的校验错误精简成一行提示 */
    private String describeBody(String raw) {
        if (raw == null || raw.isBlank()) {
            return "无返回内容";
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            StringBuilder text = new StringBuilder(node.path("error").path("message").asText(""));
            JsonNode nodeErrors = node.path("node_errors");
            Iterator<String> names = nodeErrors.fieldNames();
            while (names.hasNext()) {
                String name = names.next();
                JsonNode errors = nodeErrors.path(name).path("errors");
                if (errors.isArray() && errors.size() > 0) {
                    text.append("；节点 ").append(name).append("：")
                            .append(errors.get(0).path("message").asText(""))
                            .append(errors.get(0).path("details").asText(""));
                }
            }
            String result = text.toString().trim();
            return result.isBlank() ? raw : result;
        } catch (IOException e) {
            return raw;
        }
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private void sleep() {
        try {
            Thread.sleep(Math.max(500, properties.getPollIntervalMs()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.REMOTE_ERROR, "等待生成结果被中断");
        }
    }
}
