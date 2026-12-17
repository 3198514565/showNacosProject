package com.shownacos.novel.generate.service;

import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class ComfyWorkflowFactory {

    private static final String NEGATIVE_IMAGE = "低质量，模糊，变形，文字水印";
    private static final String NEGATIVE_VIDEO = "模糊，低质量，画面抖动，严重变形";

    /**
     * 提取局部负面词的方法
     */
    private String[] extractPrompt(String rawPrompt) {
        String positive = rawPrompt;
        String negative = "";
        // 匹配 [负面: xxx] / [负向: xxx] / [负面词: xxx] / [负向词: xxx]
        // 也兼容中文冒号和英文冒号
        java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\[(?:负面词?|负向词?|negative):?\\s*([^\\]]+)\\]", java.util.regex.Pattern.CASE_INSENSITIVE);
        java.util.regex.Matcher matcher = pattern.matcher(rawPrompt);

        if (matcher.find()) {
            negative = matcher.group(1).trim();
            positive = matcher.replaceAll("").trim();
        }
        return new String[]{positive, negative};
    }

    /**
     * 双人同框隔离兜底。
     * 前端在双人模式下已经强制拼接防分屏/防融合负面词，这里再兜底一次：
     * 只要正向提示词里同时出现男女锚点（或 "two characters"），就把防串扰负面词补齐，
     * 避免任何入口提交的双人图出现左右分屏或特征互相污染。
     */
    private String enforceDualCharacterIsolation(String prompt, String negative) {
        if (prompt == null || prompt.isBlank()) return negative;
        String lower = prompt.toLowerCase(Locale.ROOT);
        boolean dual = (lower.contains("1boy") && lower.contains("1girl"))
                || lower.contains("two characters")
                || lower.contains("two people together");
        if (!dual) return negative;

        String[] antiFusion = {
                "split screen", "two panels", "separate", "alone",
                "duplicate face", "fused characters", "two heads on one body",
                "morphing", "multiple views", "bad anatomy",
                "merged faces", "gender confusion"
        };
        StringBuilder sb = new StringBuilder(negative == null ? "" : negative);
        String current = sb.toString().toLowerCase(Locale.ROOT);
        for (String word : antiFusion) {
            if (!current.contains(word)) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(word);
            }
        }
        return sb.toString();
    }
    /**
     * 图生图工作流
     */
    public Map<String, Object> imageToImageWorkflow(String model, String clipModel, String vaeModel,
                                                    String refImageName, String prompt, String globalNegative,
                                                    int width, int height, int refWidth, int refHeight,
                                                    long seed, double denoise,
                                                    List<String> characterPrompts) {
        String[] parsed = extractPrompt(prompt);
        String finalPositive = parsed[0];

        // 拼接负面词：系统默认 + 全局 + 局部
        StringBuilder negBuilder = new StringBuilder(NEGATIVE_IMAGE);
        if (globalNegative != null && !globalNegative.isBlank()) negBuilder.append(", ").append(globalNegative.trim());
        if (!parsed[1].isEmpty()) negBuilder.append(", ").append(parsed[1]);
        String finalNegative = enforceDualCharacterIsolation(finalPositive, negBuilder.toString());

        // z_image 是 UNET（diffusion_models）而不是 checkpoint，
        // 之前图生图一律用 CheckpointLoaderSimple，导致 ckpt_name 校验失败（z_image 不在 checkpoint 列表里）
        if (isZImage(model)) {
            return zImageToImageWorkflow(model, clipModel, vaeModel, refImageName, finalPositive, finalNegative,
                    width, height, refWidth, refHeight, seed, denoise, characterPrompts);
        }

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("1", node("CheckpointLoaderSimple", Map.of("ckpt_name", model)));

        // 双人同框：两人的外貌直接并进同一段提示词，不再用区域条件切画布
        graph.put("2", node("CLIPTextEncode",
                Map.of("text", withStyle(dualPrompt(finalPositive, characterPrompts), "画面清晰，细节丰富"), "clip", link("1", 1))));
        graph.put("3", node("CLIPTextEncode", Map.of("text", finalNegative, "clip", link("1", 1))));
        List<Object> positiveLink = link("2", 0);

        // 加载参考图
        graph.put("4", node("LoadImage", Map.of("image", refImageName)));
        // 图像缩放
        graph.put("5", node("ImageScale", Map.of("image", link("4", 0), "width", width, "height", height, "upscale_method", "nearest-exact", "crop", "disabled")));
        // 图像转 Latent
        graph.put("6", node("VAEEncode", Map.of("pixels", link("5", 0), "vae", link("1", 2))));

        // KSampler，注意 denoise（重绘幅度）
        graph.put("7", node("KSampler", Map.of(
                "model", link("1", 0), "seed", seed, "steps", 20, "cfg", 7.0,
                "sampler_name", "dpmpp_2m", "scheduler", "karras",
                "positive", positiveLink, "negative", link("3", 0),
                "latent_image", link("6", 0), "denoise", denoise)));

        graph.put("8", node("VAEDecode", Map.of("samples", link("7", 0), "vae", link("1", 2))));
        graph.put("9", node("SaveImage", Map.of("images", link("8", 0), "filename_prefix", "shownacos-i2i")));
        return graph;
    }

    /**
     * z_image 图生图：UNETLoader + CLIPLoader(qwen_image) + VAELoader，
     * 参考图等比缩放后按 denoise 重绘，cfg 保持 1.0（turbo 模型不靠负面词）。
     * 参考图宽高比和目标画布不一致时补边，补出来的区域交给 inpaint 重新画。
     */
    private Map<String, Object> zImageToImageWorkflow(String unet, String clip, String vae,
                                                      String refImageName, String prompt, String negativePrompt,
                                                      int width, int height, int refWidth, int refHeight,
                                                      long seed, double denoise,
                                                      List<String> characterPrompts) {
        String positiveText = withStyle(dualPrompt(prompt, characterPrompts), "画面清晰，细节丰富，电影质感");
        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("1", node("UNETLoader", Map.of("unet_name", unet, "weight_dtype", "default")));
        graph.put("2", node("CLIPLoader", Map.of("clip_name", clip, "type", "qwen_image")));
        graph.put("3", node("VAELoader", Map.of("vae_name", vae)));
        graph.put("4", node("CLIPTextEncode", Map.of("text", positiveText, "clip", link("2", 0))));
        graph.put("5", node("CLIPTextEncode", Map.of("text", negativePrompt, "clip", link("2", 0))));
        graph.put("6", node("LoadImage", Map.of("image", refImageName)));

        // 等比缩放 + 补边：先把参考图完整塞进目标画布（不拉伸变形），
        // 剩下的空白由 ImagePadForOutpaint 补。
        // 注意不能直接用 VAEEncodeForInpaint：它会把 mask 区域涂成灰色(0.5)再编码，
        // 只要 denoise < 1，这层灰就会留在成片上，补边处变成一块灰板。
        // 正确做法是 VAEEncode 原图 + SetLatentNoiseMask，让采样器只在补边区域加噪；
        // 补边区域必须 denoise=1.0 才能从纯噪声画出来。
        int[] fit = fitInside(refWidth, refHeight, width, height);
        boolean padded = fit[0] != width || fit[1] != height;
        graph.put("7", node("ImageScale", Map.of("image", link("6", 0), "width", fit[0], "height", fit[1],
                "upscale_method", "lanczos", "crop", "disabled")));
        double samplerDenoise = denoise;
        if (padded) {
            int padW = width - fit[0];
            int padH = height - fit[1];
            int left = padW / 2;
            int top = padH / 2;
            graph.put("8", node("ImagePadForOutpaint", Map.of(
                    "image", link("7", 0),
                    "left", left, "top", top,
                    "right", padW - left, "bottom", padH - top,
                    "feathering", 32)));
            graph.put("9", node("VAEEncode", Map.of("pixels", link("8", 0), "vae", link("3", 0))));
            graph.put("13", node("SetLatentNoiseMask", Map.of(
                    "samples", link("9", 0), "mask", link("8", 1))));
            samplerDenoise = 1.0;
        } else {
            graph.put("9", node("VAEEncode", Map.of("pixels", link("7", 0), "vae", link("3", 0))));
        }
        graph.put("10", node("KSampler", Map.of(
                "model", link("1", 0), "seed", seed, "steps", 8, "cfg", 1.0,
                "sampler_name", "euler", "scheduler", "simple",
                "positive", link("4", 0), "negative", link("5", 0),
                "latent_image", link(padded ? "13" : "9", 0), "denoise", samplerDenoise)));
        graph.put("11", node("VAEDecode", Map.of("samples", link("10", 0), "vae", link("3", 0))));
        graph.put("12", node("SaveImage", Map.of("images", link("11", 0), "filename_prefix", "shownacos-i2i")));
        return graph;
    }

    /**
     * 把 srcW×srcH 等比缩到不超过 maxW×maxH，并对齐到 8 的倍数（VAE 的硬要求）。
     * 参考图尺寸未知时直接返回目标尺寸，退化成旧行为。
     */
    private int[] fitInside(int srcW, int srcH, int maxW, int maxH) {
        int targetW = align8(maxW);
        int targetH = align8(maxH);
        if (srcW <= 0 || srcH <= 0) {
            return new int[]{targetW, targetH};
        }
        double scale = Math.min(maxW / (double) srcW, maxH / (double) srcH);
        int w = Math.min(align8((int) Math.round(srcW * scale)), targetW);
        int h = Math.min(align8((int) Math.round(srcH * scale)), targetH);
        return new int[]{Math.max(8, w), Math.max(8, h)};
    }

    private int align8(int value) {
        return Math.max(8, value / 8 * 8);
    }

    /**
     * 图生视频工作流 (基于 LTXV)
     */
    public Map<String, Object> videoFromImageWorkflow(String checkpoint, String clip, String refImageName,
                                                      String prompt, String globalNegative, int width, int height, int frames, int fps, long seed, double denoise) {
        String[] parsed = extractPrompt(prompt);
        String finalPositive = parsed[0];
        StringBuilder negBuilder = new StringBuilder(NEGATIVE_VIDEO);
        if (globalNegative != null && !globalNegative.isBlank()) negBuilder.append(", ").append(globalNegative.trim());
        if (!parsed[1].isEmpty()) negBuilder.append(", ").append(parsed[1]);
        String finalNegative = negBuilder.toString();

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("1", node("CheckpointLoaderSimple", Map.of("ckpt_name", checkpoint)));
        graph.put("2", node("CLIPLoader", Map.of("clip_name", clip, "type", "ltxv")));
        graph.put("3", node("CLIPTextEncode", Map.of("text", withStyle(finalPositive, "镜头平稳，细节丰富"), "clip", link("2", 0))));
        graph.put("4", node("CLIPTextEncode", Map.of("text", finalNegative, "clip", link("2", 0))));

        graph.put("5", node("LTXVConditioning", Map.of("positive", link("3", 0), "negative", link("4", 0), "frame_rate", fps)));
        graph.put("6", node("LoadImage", Map.of("image", refImageName)));
        graph.put("7", node("ImageScale", Map.of("image", link("6", 0), "width", width, "height", height, "upscale_method", "nearest-exact", "crop", "disabled")));
        graph.put("8", node("EmptyLTXVLatentVideo", Map.of("width", width, "height", height, "length", frames, "batch_size", 1)));

        graph.put("9", node("LTXVScheduler", Map.of("steps", 8, "max_shift", 2.05, "base_shift", 0.95, "stretch", true, "terminal", 0.1, "latent", link("8", 0))));
        graph.put("10", node("KSamplerSelect", Map.of("sampler_name", "euler")));
        graph.put("11", node("SamplerCustom", Map.of(
                "model", link("1", 0), "add_noise", true, "noise_seed", seed, "cfg", 1.0,
                "positive", link("5", 0), "negative", link("5", 1),
                "sampler", link("10", 0), "sigmas", link("9", 0), "latent_image", link("8", 0))));

        graph.put("12", node("VAEDecode", Map.of("samples", link("11", 0), "vae", link("1", 2))));
        graph.put("13", node("CreateVideo", Map.of("images", link("12", 0), "fps", fps)));
        graph.put("14", node("SaveVideo", Map.of("video", link("13", 0), "filename_prefix", "shownacos-i2v", "format", "mp4")));
        return graph;
    }

    public String resolveImageModel(ComfyUIClient.ComfyStatus status) {
        if (status == null || !status.available()) return null;
        if (match(status.unets(), "z_image") != null) return match(status.unets(), "z_image");
        for (String checkpoint : status.checkpoints()) {
            if (!isLtxv(checkpoint)) return checkpoint;
        }
        return null;
    }

    public String resolveVideoModel(ComfyUIClient.ComfyStatus status) {
        if (status == null || !status.available()) return null;
        return match(status.checkpoints(), "ltxv");
    }

    public boolean isZImage(String model) {
        return model != null && model.toLowerCase(Locale.ROOT).contains("z_image");
    }

    /**
     * 文生图工作流
     */
    public Map<String, Object> imageWorkflow(String model, String clipModel, String vaeModel,
                                             String prompt, String globalNegative, int width, int height, long seed,
                                             List<String> characterPrompts) {
        String[] parsed = extractPrompt(prompt);
        String finalPositive = parsed[0];

        StringBuilder negBuilder = new StringBuilder(NEGATIVE_IMAGE);
        if (globalNegative != null && !globalNegative.isBlank()) negBuilder.append(", ").append(globalNegative.trim());
        if (!parsed[1].isEmpty()) negBuilder.append(", ").append(parsed[1]);
        String finalNegative = enforceDualCharacterIsolation(finalPositive, negBuilder.toString());

        if (isZImage(model)) {
            return zImageWorkflow(model, clipModel, vaeModel, finalPositive, finalNegative, width, height, seed, characterPrompts);
        }
        return sdWorkflow(model, finalPositive, finalNegative, width, height, seed, characterPrompts);
    }

    private Map<String, Object> zImageWorkflow(String unet, String clip, String vae,
                                               String prompt, String negativePrompt, int width, int height, long seed,
                                               List<String> characterPrompts) {
        // z_image turbo 的 cfg 是 1.0，负面条件不参与采样；
        // 双人时把两人外貌并进正向提示词，靠正向描述保证「一个画面里两个人」，不做左右分区。
        String positiveText = withStyle(dualPrompt(prompt, characterPrompts), "画面清晰，细节丰富，电影质感");
        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("1", node("UNETLoader", Map.of("unet_name", unet, "weight_dtype", "default")));
        graph.put("2", node("CLIPLoader", Map.of("clip_name", clip, "type", "qwen_image")));
        graph.put("3", node("VAELoader", Map.of("vae_name", vae)));
        graph.put("4", node("CLIPTextEncode", Map.of("text", positiveText, "clip", link("2", 0))));
        graph.put("5", node("CLIPTextEncode", Map.of("text", negativePrompt, "clip", link("2", 0))));
        graph.put("6", node("EmptySD3LatentImage", Map.of("width", width, "height", height, "batch_size", 1)));
        graph.put("7", node("KSampler", Map.of(
                "model", link("1", 0), "seed", seed, "steps", 8, "cfg", 1.0,
                "sampler_name", "euler", "scheduler", "simple",
                "positive", link("4", 0), "negative", link("5", 0),
                "latent_image", link("6", 0), "denoise", 1.0)));
        graph.put("8", node("VAEDecode", Map.of("samples", link("7", 0), "vae", link("3", 0))));
        graph.put("9", node("SaveImage", Map.of("images", link("8", 0), "filename_prefix", "shownacos-gen")));
        return graph;
    }

    private Map<String, Object> sdWorkflow(String checkpoint, String prompt, String negativePrompt,
                                            int width, int height, long seed, List<String> characterPrompts) {
        // 双人同框：合并描述，不用 ConditioningSetAreaPercentage 切左右半区，
        // 否则模型容易把画布当成两张图拼在一起（也就是用户看到的「明显分割」）。
        String positiveText = withStyle(dualPrompt(prompt, characterPrompts), "画面清晰，细节丰富，电影质感");
        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("1", node("CheckpointLoaderSimple", Map.of("ckpt_name", checkpoint)));
        graph.put("2", node("CLIPTextEncode", Map.of("text", positiveText, "clip", link("1", 1))));
        graph.put("3", node("CLIPTextEncode", Map.of("text", negativePrompt, "clip", link("1", 1))));
        graph.put("4", node("EmptyLatentImage", Map.of("width", width, "height", height, "batch_size", 1)));
        graph.put("5", node("KSampler", Map.of(
                "model", link("1", 0), "seed", seed, "steps", 24, "cfg", 7.0,
                "sampler_name", "dpmpp_2m", "scheduler", "karras",
                "positive", link("2", 0), "negative", link("3", 0),
                "latent_image", link("4", 0), "denoise", 1.0)));
        graph.put("6", node("VAEDecode", Map.of("samples", link("5", 0), "vae", link("1", 2))));
        graph.put("7", node("SaveImage", Map.of("images", link("6", 0), "filename_prefix", "shownacos-gen")));
        return graph;
    }

    /**
     * 文生视频工作流
     */
    public Map<String, Object> videoWorkflow(String checkpoint, String clip, String prompt, String globalNegative,
                                             int width, int height, int frames, int fps, long seed) {
        String[] parsed = extractPrompt(prompt);
        String finalPositive = parsed[0];

        StringBuilder negBuilder = new StringBuilder(NEGATIVE_VIDEO);
        if (globalNegative != null && !globalNegative.isBlank()) negBuilder.append(", ").append(globalNegative.trim());
        if (!parsed[1].isEmpty()) negBuilder.append(", ").append(parsed[1]);
        String finalNegative = negBuilder.toString();

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("1", node("CheckpointLoaderSimple", Map.of("ckpt_name", checkpoint)));
        graph.put("2", node("CLIPLoader", Map.of("clip_name", clip, "type", "ltxv")));
        graph.put("3", node("CLIPTextEncode", Map.of("text", withStyle(finalPositive, "镜头平稳，细节丰富"), "clip", link("2", 0))));
        graph.put("4", node("CLIPTextEncode", Map.of("text", finalNegative, "clip", link("2", 0))));
        graph.put("5", node("LTXVConditioning", Map.of("positive", link("3", 0), "negative", link("4", 0), "frame_rate", fps)));
        graph.put("6", node("EmptyLTXVLatentVideo", Map.of("width", width, "height", height, "length", frames, "batch_size", 1)));
        graph.put("7", node("LTXVScheduler", Map.of("steps", 8, "max_shift", 2.05, "base_shift", 0.95, "stretch", true, "terminal", 0.1, "latent", link("6", 0))));
        graph.put("8", node("KSamplerSelect", Map.of("sampler_name", "euler")));
        graph.put("9", node("SamplerCustom", Map.of(
                "model", link("1", 0), "add_noise", true, "noise_seed", seed, "cfg", 1.0,
                "positive", link("5", 0), "negative", link("5", 1),
                "sampler", link("8", 0), "sigmas", link("7", 0), "latent_image", link("6", 0))));
        graph.put("10", node("VAEDecode", Map.of("samples", link("9", 0), "vae", link("1", 2))));
        graph.put("11", node("CreateVideo", Map.of("images", link("10", 0), "fps", fps)));
        graph.put("12", node("SaveVideo", Map.of("video", link("11", 0), "filename_prefix", "shownacos-gen", "format", "mp4")));
        return graph;
    }

    public String resolveVideoClip(ComfyUIClient.ComfyStatus status) {
        String matched = match(status.clips(), "t5xxl");
        if (matched != null) return matched;
        return status.clips().isEmpty() ? null : status.clips().get(0);
    }

    public String resolveImageClip(ComfyUIClient.ComfyStatus status) {
        // z_image 用的是 Qwen3 文本编码器（qwen_3_4b）。
        // 千万不能再按 "qwen" 模糊匹配：装了 Qwen-Image-Edit 之后，列表里会多出
        // qwen_2.5_vl_7b_fp8_scaled，它输出 3584 维，而 z_image 只要 2560 维，
        // 混用会直接报 KSampler: Given normalized_shape=[2560] ... got input of size[1, 37, 3584]。
        String matched = match(status.clips(), "qwen_3");
        if (matched != null) return matched;
        matched = match(status.clips(), "qwen3");
        if (matched != null) return matched;
        for (String clip : status.clips()) {
            String lower = clip.toLowerCase(Locale.ROOT);
            if (lower.contains("qwen") && !lower.contains("vl")) return clip;
        }
        return status.clips().isEmpty() ? null : status.clips().get(0);
    }

    public String resolveImageVae(ComfyUIClient.ComfyStatus status) {
        String matched = match(status.vaes(), "ae.");
        return matched != null ? matched : (status.vaes().isEmpty() ? null : status.vaes().get(0));
    }

    private String match(List<String> values, String keyword) {
        if (values == null) return null;
        for (String value : values) {
            if (value != null && value.toLowerCase(Locale.ROOT).contains(keyword)) return value;
        }
        return null;
    }

    private boolean isLtxv(String checkpoint) {
        return checkpoint != null && checkpoint.toLowerCase(Locale.ROOT).contains("ltxv");
    }

    /**
     * 双人同框：把两人的外貌描述并进同一段提示词。
     * <p>
     * 曾经用 ConditioningSetAreaPercentage 把画布切成左右两半各管一个角色，
     * 但模型会把两个半区当成两张图分别构图，出图出现明显的中缝 / 重复人物（也就是「分割」）。
     * 现在统一走一段提示词 + 单一场景描述，不再切画布。
     * </p>
     */
    public String dualPrompt(String prompt, List<String> characterPrompts) {
        String base = prompt == null ? "" : prompt.trim();
        if (characterPrompts == null || characterPrompts.size() != 2) {
            return base;
        }
        StringBuilder text = new StringBuilder(base);
        if (!base.isEmpty()) {
            text.append(", ");
        }
        text.append(characterPrompts.get(0).trim())
                .append(", ")
                .append(characterPrompts.get(1).trim())
                .append(", both characters in the same frame, one continuous scene, single shot, interacting naturally");
        return text.toString();
    }

    private String withStyle(String prompt, String style) {        String text = prompt == null ? "" : prompt.trim();
        return text.isBlank() ? style : text + "，" + style;
    }

    /**
     * Qwen-Image-Edit：参考图只提供长相，画面完全按提示词重新生成。
     * 这是「用参考图的脸 + 文字描述生成新图」最直接的方式，不依赖换脸插件。
     * 节点结构与 ComfyUI 官方 Qwen-Image-Edit 模板一致。
     */
    public Map<String, Object> qwenEditWorkflow(ComfyUIClient.QwenEditModels models, String refImageName,
                                                String prompt, String negativePrompt,
                                                int width, int height, long seed,
                                                List<String> characterPrompts) {
        return qwenEditWorkflow(models, refImageName, prompt, negativePrompt, width, height, seed,
                characterPrompts, null);
    }

    /**
     * 同上，但可以多挂一遍「脸部重绘」。
     * <p>
     * 全身构图时脸只有几十像素，第一阶段无论怎么调都不像；
     * 第二阶段用 MediaPipe 检出人脸，只在那块区域以参考脸为条件、按原图像素重绘一次。
     * detectorModel 为 null 时退化成单阶段。
     */
    public Map<String, Object> qwenEditWorkflow(ComfyUIClient.QwenEditModels models, String refImageName,
                                                String prompt, String negativePrompt,
                                                int width, int height, long seed,
                                                List<String> characterPrompts, String detectorModel) {
        return qwenEditWorkflow(models, refImageName, prompt, negativePrompt, width, height, seed,
                characterPrompts, detectorModel, false);
    }

    /**
     * @param swapFace 本机装了自研换脸节点（ShowNacosFaceSwap）时置 true：
     *                 出图后直接把参考图的脸换上去，比二阶段重绘准得多，也不再需要第二次采样。
     */
    public Map<String, Object> qwenEditWorkflow(ComfyUIClient.QwenEditModels models, String refImageName,
                                                String prompt, String negativePrompt,
                                                int width, int height, long seed,
                                                List<String> characterPrompts, String detectorModel,
                                                boolean swapFace) {
        // 前置一句「用参考图的脸」的锚点：Qwen-Image-Edit 对身份描述很敏感，
        // 不写这句时它会把参考图当风格参考，五官容易漂；
        // 同时明确禁止「并排对照/分屏」，否则它会把人像和参考图拼成左右两半
        String identityAnchor = "直接使用参考图中人物的脸、五官和发型（不要把人物和参考图并排摆放，不要分屏，不要对照图），只改变身体、动作、服装和场景：";
        String positiveText = identityAnchor + withStyle(dualPrompt(prompt, characterPrompts), "画面清晰，细节丰富，电影质感");
        StringBuilder negBuilder = new StringBuilder(NEGATIVE_IMAGE);
        if (negativePrompt != null && !negativePrompt.isBlank()) {
            negBuilder.append(", ").append(negativePrompt.trim());
        }
        String negativeText = negBuilder.toString();

        Map<String, Object> graph = new LinkedHashMap<>();
        graph.put("1", node("UNETLoader", Map.of("unet_name", models.unet(), "weight_dtype", "default")));
        graph.put("2", node("ModelSamplingAuraFlow", Map.of("model", link("1", 0), "shift", 3.0)));
        graph.put("3", node("CLIPLoader", Map.of("clip_name", models.clip(), "type", "qwen_image")));
        graph.put("4", node("VAELoader", Map.of("vae_name", models.vae())));
        graph.put("5", node("LoadImage", Map.of("image", refImageName)));
        // 参考图通过 vae 编进条件，人物长相由它决定，构图由 prompt 决定
        graph.put("6", node("TextEncodeQwenImageEditPlus", Map.of(
                "clip", link("3", 0), "prompt", positiveText,
                "vae", link("4", 0), "image1", link("5", 0))));
        graph.put("7", node("TextEncodeQwenImageEditPlus", Map.of(
                "clip", link("3", 0), "prompt", negativeText,
                "vae", link("4", 0), "image1", link("5", 0))));
        graph.put("8", node("EmptySD3LatentImage", Map.of("width", width, "height", height, "batch_size", 1)));
        graph.put("9", node("KSampler", Map.of(
                "model", link("2", 0), "seed", seed, "steps", 20, "cfg", 2.5,
                "sampler_name", "euler", "scheduler", "simple",
                "positive", link("6", 0), "negative", link("7", 0),
                "latent_image", link("8", 0), "denoise", 1.0)));
        graph.put("10", node("VAEDecode", Map.of("samples", link("9", 0), "vae", link("4", 0))));

        if (detectorModel == null) {
            graph.put("11", node("SaveImage", Map.of("images", link("10", 0), "filename_prefix", "shownacos-qwen-edit")));
            return graph;
        }

        // ---- 换脸：出图后把参考图的脸直接贴上去 ----
        // 比起再采样一次，这条路是真正的「同一张脸」，代价只有一次 onnx 推理（几十毫秒）
        if (swapFace) {
            graph.put("12", node("LoadMediaPipeFaceLandmarker", Map.of("model_name", detectorModel)));
            // 13 在成片上找脸
            graph.put("13", node("MediaPipeFaceLandmarker", Map.of(
                    "face_detection_model", link("12", 0),
                    "image", link("10", 0),
                    "detector_variant", "full",
                    "num_faces", 1,
                    "min_confidence", 0.35,
                    "missing_frame_fallback", "previous")));
            // 22 在参考图上找脸（取长相）
            graph.put("22", node("MediaPipeFaceLandmarker", Map.of(
                    "face_detection_model", link("12", 0),
                    "image", link("5", 0),
                    "detector_variant", "full",
                    "num_faces", 1,
                    "min_confidence", 0.35,
                    "missing_frame_fallback", "previous")));
            graph.put("23", node("ShowNacosFaceSwap", Map.of(
                    "target_image", link("10", 0),
                    "target_landmarks", link("13", 0),
                    "source_image", link("5", 0),
                    "source_landmarks", link("22", 0))));
            graph.put("20", node("SaveImage", Map.of("images", link("23", 0), "filename_prefix", "shownacos-qwen-edit")));
            return graph;
        }

        // ---- 第二阶段：只重绘脸 ----
        // 12 载入人脸检测模型 → 13 检测 → 14 得到脸的 mask → 15 向外扩一圈羽化
        graph.put("12", node("LoadMediaPipeFaceLandmarker", Map.of("model_name", detectorModel)));
        graph.put("13", node("MediaPipeFaceLandmarker", Map.of(
                "face_detection_model", link("12", 0),
                "image", link("10", 0),
                "detector_variant", "full",
                "num_faces", 1,
                "min_confidence", 0.35,
                "missing_frame_fallback", "previous")));
        graph.put("14", node("MediaPipeFaceMask", Map.of(
                "face_landmarks", link("13", 0), "regions", "all")));
        graph.put("15", node("GrowMask", Map.of(
                "mask", link("14", 0), "expand", 16, "tapered_corners", true)));
        // 16 把整张图编码成 latent
        graph.put("16", node("VAEEncode", Map.of("pixels", link("10", 0), "vae", link("4", 0))));
        // 21 只在脸部区域加噪（不能用 VAEEncodeForInpaint：它会把脸涂成灰色，
        //     denoise<1 时灰块会直接留在成片上，这就是上一版成片脸上那块灰）
        graph.put("21", node("SetLatentNoiseMask", Map.of(
                "samples", link("16", 0), "mask", link("15", 0))));
        // 17 脸部专用条件：写上「完全相同的五官」，denoise 降到 0.6，尽量贴回参考图
        graph.put("17", node("TextEncodeQwenImageEditPlus", Map.of(
                "clip", link("3", 0),
                "prompt", "保持参考图中人物完全相同的五官、脸型、眼睛和嘴唇，清晰自然的人像特写",
                "vae", link("4", 0), "image1", link("5", 0))));
        graph.put("18", node("KSampler", Map.of(
                "model", link("2", 0), "seed", seed + 1, "steps", 12, "cfg", 2.0,
                "sampler_name", "euler", "scheduler", "simple",
                "positive", link("17", 0), "negative", link("7", 0),
                "latent_image", link("21", 0), "denoise", 0.6)));
        graph.put("19", node("VAEDecode", Map.of("samples", link("18", 0), "vae", link("4", 0))));
        graph.put("20", node("SaveImage", Map.of("images", link("19", 0), "filename_prefix", "shownacos-qwen-edit")));
        return graph;
    }

    /**
     * 在图片工作流的保存节点前插入 ReActor：
     * 先按提示词生成画面，再用参考图的脸替换，构图和长相互不牵制。
     */
    public Map<String, Object> withFaceSwap(Map<String, Object> graph, String faceImageName,
                                            ComfyUIClient.FaceSwapNode reactor) {
        String saveId = null;
        for (Map.Entry<String, Object> entry : graph.entrySet()) {
            if (isClass(entry.getValue(), "SaveImage")) {
                saveId = entry.getKey();
                break;
            }
        }
        if (saveId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "工作流里没有 SaveImage 节点，无法接入换脸");
        }
        Map<String, Object> saveInputs = inputsOf(graph.get(saveId));
        Object imagesLink = saveInputs.get("images");

        // 只复用确实加载了参考脸的节点；多图工作流里的第一个 LoadImage 可能是姿势图、背景图等其他输入
        String faceNodeId = null;
        for (Map.Entry<String, Object> entry : graph.entrySet()) {
            if (isClass(entry.getValue(), "LoadImage")
                    && faceImageName.equals(inputsOf(entry.getValue()).get("image"))) {
                faceNodeId = entry.getKey();
                break;
            }
        }
        if (faceNodeId == null) {
            faceNodeId = nextId(graph);
            graph.put(faceNodeId, node("LoadImage", Map.of("image", faceImageName)));
        }

        String reactorId = nextId(graph);
        Map<String, Object> reactorInputs = new LinkedHashMap<>(reactor.inputs());
        reactorInputs.put("input_image", imagesLink);
        reactorInputs.put("source_image", link(faceNodeId, 0));
        graph.put(reactorId, node(reactor.classType(), reactorInputs));

        // 所有从同一张画面保存的节点都改接换脸结果
        for (Map.Entry<String, Object> entry : graph.entrySet()) {
            if (!isClass(entry.getValue(), "SaveImage")) {
                continue;
            }
            Map<String, Object> inputs = inputsOf(entry.getValue());
            if (imagesLink != null && imagesLink.equals(inputs.get("images"))) {
                inputs.put("images", link(reactorId, 0));
            }
        }
        return graph;
    }

    private boolean isClass(Object graphNode, String classType) {
        return graphNode instanceof Map<?, ?> map && classType.equals(map.get("class_type"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> inputsOf(Object graphNode) {
        if (graphNode instanceof Map<?, ?> map && map.get("inputs") instanceof Map<?, ?> inputs) {
            return (Map<String, Object>) inputs;
        }
        return new LinkedHashMap<>();
    }

    private String nextId(Map<String, Object> graph) {
        int max = 0;
        for (String key : graph.keySet()) {
            try {
                max = Math.max(max, Integer.parseInt(key));
            } catch (NumberFormatException ignored) {
                // 非数字节点 id 不参与计算
            }
        }
        return String.valueOf(max + 1);
    }

    private Map<String, Object> node(String classType, Map<String, Object> inputs) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("class_type", classType);
        node.put("inputs", inputs);
        return node;
    }

    private List<Object> link(String nodeId, int output) {
        return List.of(nodeId, output);
    }
}