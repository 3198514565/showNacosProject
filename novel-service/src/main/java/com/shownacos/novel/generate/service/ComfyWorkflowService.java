package com.shownacos.novel.generate.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.novel.generate.vo.WorkflowOptionVO;
import com.shownacos.novel.generate.vo.WorkflowRecommendVO;
import com.shownacos.novel.generate.vo.WorkflowRequirementVO;
import com.shownacos.novel.media.service.MediaLibraryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * ComfyUI 工作流管理：列出用户目录里的工作流 JSON，按内容自动推荐，并按需注入提示词后执行。
 */
@Slf4j
@Service
public class ComfyWorkflowService {

    /** 文本里出现这些词时，自动模式优先推荐文字生视频 */
    private static final Pattern VIDEO_HINTS = Pattern.compile(
            "视频|镜头|运镜|动画|动起来|飘动|流动|行走|奔跑|飞行|飞翔|海浪|风声|延时|动态|"
                    + "video|motion|camera|animate|animation|cinematic|pan|zoom|walking|flying",
            Pattern.CASE_INSENSITIVE);

    private static final String WORKFLOW_DIR = "workflows";

    /** 导入到服务端的工作流，id 前缀用于和 ComfyUI 里的同名文件区分 */
    private static final String LOCAL_ID_PREFIX = "local:";

    /** 单个导入工作流的体积上限，避免异常文件把磁盘写爆 */
    private static final int MAX_IMPORT_CHARS = 4 * 1024 * 1024;

    private final ComfyUIClient client;
    private final ComfyWorkflowConverter converter;
    private final WorkflowRequirementAnalyzer analyzer;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** 页面导入的工作流存放目录（媒体库根目录下） */
    private final Path localDir;

    public ComfyWorkflowService(ComfyUIClient client, ComfyWorkflowConverter converter,
                                WorkflowRequirementAnalyzer analyzer,
                                MediaLibraryService mediaLibraryService) {
        this.client = client;
        this.converter = converter;
        this.analyzer = analyzer;
        this.localDir = mediaLibraryService.getRoot().resolve(WORKFLOW_DIR);
    }

    /** 已保存的工作流模板 */
    public record Prepared(String id, String name, String kind, Map<String, Object> graph) {
    }

    /** 列出页面导入到服务端的工作流 + ComfyUI 用户目录下所有工作流 */
    public List<WorkflowOptionVO> list() {
        List<WorkflowOptionVO> options = new ArrayList<>();
        options.addAll(listLocal());
        List<String> files;
        try {
            files = client.listUserData(WORKFLOW_DIR);
        } catch (Exception e) {
            // ComfyUI 没启动时也要能选导入的工作流，所以这里只记日志
            log.warn("读取 ComfyUI 工作流列表失败：{}", e.getMessage());
            options.sort(Comparator.comparing(WorkflowOptionVO::getName));
            return options;
        }
        for (String file : files) {
            // 这个版本的 ComfyUI 列表返回的是「文件名」，读取时要带上目录
            String path = file.contains("/") ? file : WORKFLOW_DIR + "/" + file;
            try {
                options.add(describe(path, parse(client.userData(path))));
            } catch (Exception e) {
                log.warn("解析工作流失败：{}，原因：{}", path, e.getMessage());
            }
        }
        options.sort(Comparator.comparing(WorkflowOptionVO::getName));
        return options;
    }

    /** 按 id 取工作流元信息 */
    public WorkflowOptionVO find(String id) {
        return list().stream().filter(option -> option.getId().equals(id)).findFirst().orElse(null);
    }

    /** 导入一份工作流 JSON，保存到媒体库的 workflows 目录，返回列表项 */
    public WorkflowOptionVO importWorkflow(String name, JsonNode workflow) {
        if (workflow == null || workflow.isNull() || !workflow.isObject()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "工作流 JSON 必须是一个对象");
        }
        boolean api = converter.isApiFormat(workflow);
        if (!api && !workflow.has("nodes") && !workflow.has("links")) {
            throw new BusinessException(ResultCode.PARAM_ERROR,
                    "无法识别的工作流格式：需要 ComfyUI 导出的 workflow JSON 或 API 格式 JSON");
        }
        String json;
        try {
            json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(workflow);
        } catch (Exception e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "工作流序列化失败：" + e.getMessage());
        }
        if (json.length() > MAX_IMPORT_CHARS) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "工作流文件过大（超过 4MB）");
        }
        String base = sanitizeName(name);
        if (base.isEmpty()) {
            base = "imported-workflow";
        }
        try {
            Files.createDirectories(localDir);
            // 同名文件直接覆盖：重复导入同一个工作流的更新版时，不会堆出 xxx-2.json
            String fileName = base + ".json";
            Path target = localDir.resolve(fileName).normalize();
            if (!target.startsWith(localDir.normalize())) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "非法的文件名：" + name);
            }
            boolean overwrite = Files.exists(target);
            Files.writeString(target, json, StandardCharsets.UTF_8);
            WorkflowOptionVO vo = describe(LOCAL_ID_PREFIX + fileName, workflow);
            log.info("{}工作流：{}（{} 个节点）", overwrite ? "覆盖" : "导入", fileName, vo.getNodeCount());
            return vo;
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "工作流保存失败：" + e.getMessage());
        }
    }

    /** 删除导入的工作流；ComfyUI 里的工作流不在这里删，避免误删用户自己的文件 */
    public void delete(String id) {
        if (id == null || !id.startsWith(LOCAL_ID_PREFIX)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "只能删除页面导入的工作流");
        }
        String fileName = id.substring(LOCAL_ID_PREFIX.length());
        Path target = localDir.resolve(fileName).normalize();
        if (!target.startsWith(localDir.normalize()) || !Files.exists(target)) {
            return;
        }
        try {
            Files.delete(target);
        } catch (IOException e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "工作流删除失败：" + e.getMessage());
        }
    }

    /** 载入并转换为接口格式；解析失败抛业务异常 */
    public Prepared load(String id) {
        JsonNode root = parse(readWorkflow(id));
        Map<String, Object> graph = converter.isApiFormat(root)
                ? objectMapper.convertValue(root, new TypeReference<LinkedHashMap<String, Object>>() {
        })
                : converter.toApiFormat(root, safeObjectInfo());
        if (graph.isEmpty()) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "工作流里没有可执行节点：" + id);
        }
        WorkflowOptionVO meta = describe(id, root);
        return new Prepared(id, meta.getName(), meta.getKind(), graph);
    }

    /** 界面格式工作流需要节点定义才能把 widgets_values 还原成输入名；拿不到时退回旧逻辑 */
    private JsonNode safeObjectInfo() {
        try {
            return client.objectInfo();
        } catch (Exception e) {
            log.warn("读取 ComfyUI 节点定义失败：{}", e.getMessage());
            return null;
        }
    }

    /** 工作流的输入需求：前端选中工作流后按它渲染必填项、提示缺失的模型 */
    public WorkflowRequirementVO requirements(String id) {
        JsonNode root = parse(readWorkflow(id));
        JsonNode objectInfo = safeObjectInfo();
        Map<String, Object> graph = converter.isApiFormat(root)
                ? objectMapper.convertValue(root, new TypeReference<LinkedHashMap<String, Object>>() {
        })
                : converter.toApiFormat(root, objectInfo);
        WorkflowOptionVO meta = describe(id, root);
        WorkflowRequirementVO vo = analyzer.analyze(graph, objectInfo);
        vo.setId(meta.getId());
        vo.setName(meta.getName());
        vo.setKind(meta.getKind());
        vo.setNeedsImage(vo.isNeedsImage() || meta.isNeedsImage());
        return vo;
    }

    /** 复制一份工作流并注入本次生成的内容 */
    public Map<String, Object> instantiate(Prepared prepared, String text, String negative, int width, int height,
                                           int frames, long seed, String imageName, Double denoise) {
        Map<String, Object> graph = objectMapper.convertValue(prepared.graph(),
                new TypeReference<LinkedHashMap<String, Object>>() {
                });
        converter.inject(graph, text, negative, width, height, frames, seed, imageName, denoise);
        return graph;
    }

    /**
     * 自动推荐：模式为 auto 时按文字内容判断图片 / 视频，再挑一个不走图片输入的工作流。
     * <p>
     * 只在用户没主动选择工作流时使用，且**不包含页面导入的工作流**：
     * 导入只负责保存，必须在下拉里主动选中才会用于生成。
     */
    public WorkflowRecommendVO recommend(String text, String mode, boolean hasImage) {
        WorkflowRecommendVO vo = new WorkflowRecommendVO();
        List<WorkflowOptionVO> options = list().stream()
                .filter(option -> !option.getId().startsWith(LOCAL_ID_PREFIX))
                .toList();
        if (options.isEmpty()) {
            vo.setReason("没有可自动推荐的工作流，将使用内置流程");
            return vo;
        }
        String kind = resolveKind(mode, text);
        WorkflowOptionVO best = options.stream()
                .filter(option -> kind.equals(option.getKind()) && option.isNeedsImage() == hasImage)
                .findFirst()
                .or(() -> options.stream().filter(option -> kind.equals(option.getKind())).findFirst())
                .or(() -> options.stream().filter(option -> option.isNeedsImage() == hasImage).findFirst())
                .orElse(options.get(0));
        vo.setWorkflowId(best.getId());
        vo.setWorkflowName(best.getName());
        vo.setKind(best.getKind());
        vo.setReason("按" + decodeKind(kind) + (hasImage ? " + 输入图片" : "") + "推荐");
        return vo;
    }

    /** auto 模式按文字内容判断：出现镜头 / 动画等描述优先视频，否则图片 */
    public String resolveKind(String mode, String text) {
        if ("video".equalsIgnoreCase(mode) || "image".equalsIgnoreCase(mode)) {
            return mode.toLowerCase(Locale.ROOT);
        }
        return text != null && VIDEO_HINTS.matcher(text).find() ? "video" : "image";
    }

    private String decodeKind(String kind) {
        return "video".equals(kind) ? "视频" : "图片";
    }

    private JsonNode parse(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            throw new BusinessException(ResultCode.REMOTE_ERROR, "工作流 JSON 解析失败：" + e.getMessage());
        }
    }

    /** 读取工作流原文：local: 前缀的从媒体库读，其余交给 ComfyUI */
    private String readWorkflow(String id) {
        if (id != null && id.startsWith(LOCAL_ID_PREFIX)) {
            Path target = localDir.resolve(id.substring(LOCAL_ID_PREFIX.length())).normalize();
            if (!target.startsWith(localDir.normalize()) || !Files.exists(target)) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "导入的工作流不存在：" + id);
            }
            try {
                return Files.readString(target, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new BusinessException(ResultCode.SYSTEM_ERROR, "读取工作流失败：" + e.getMessage());
            }
        }
        return client.userData(id);
    }

    /** 页面导入的工作流列表，文件损坏时跳过 */
    private List<WorkflowOptionVO> listLocal() {
        List<WorkflowOptionVO> options = new ArrayList<>();
        if (!Files.isDirectory(localDir)) {
            return options;
        }
        try (Stream<Path> stream = Files.list(localDir)) {
            for (Path path : stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".json"))
                    .toList()) {
                try {
                    String fileName = path.getFileName().toString();
                    options.add(describe(LOCAL_ID_PREFIX + fileName,
                            parse(Files.readString(path, StandardCharsets.UTF_8))));
                } catch (Exception e) {
                    log.warn("解析导入的工作流失败：{}，原因：{}", path, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("读取导入工作流目录失败：{}，原因：{}", localDir, e.getMessage());
        }
        return options;
    }

    /** 文件名只保留中英文、数字、空格和横线，避免路径穿越和非法字符 */
    private String sanitizeName(String name) {
        if (name == null) {
            return "";
        }
        return name.trim()
                .replaceAll("(?i)\\.json$", "")
                .replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "-")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private WorkflowOptionVO describe(String file, JsonNode root) {
        boolean api = converter.isApiFormat(root);
        WorkflowOptionVO vo = new WorkflowOptionVO();
        vo.setId(file);
        String name = file.startsWith(LOCAL_ID_PREFIX) ? file.substring(LOCAL_ID_PREFIX.length()) : file;
        // 去掉 ComfyUI 的目录前缀，只留文件名做展示
        name = name.replaceAll("(?i)^" + Pattern.quote(WORKFLOW_DIR) + "[/\\\\]", "");
        vo.setName(name.replaceAll("(?i)\\.json$", ""));
        vo.setKind(api ? kindOfApi(root) : converter.kindOf(root));
        vo.setNeedsImage(api ? needsImageApi(root) : converter.needsImage(root));
        vo.setNodeCount(api ? root.size() : converter.nodeCount(root));
        vo.setSource(file.startsWith(LOCAL_ID_PREFIX) ? "local" : "comfy");
        return vo;
    }

    private String kindOfApi(JsonNode root) {
        for (JsonNode node : root) {
            String type = node.path("class_type").asText("").toLowerCase(Locale.ROOT);
            if (type.contains("savevideo") || type.contains("savewebm")
                    || type.contains("saveanimated") || type.contains("videocombine")) {
                return "video";
            }
        }
        return "image";
    }

    private boolean needsImageApi(JsonNode root) {
        for (JsonNode node : root) {
            if (node.path("class_type").asText("").toLowerCase(Locale.ROOT).contains("loadimage")) {
                return true;
            }
        }
        return false;
    }
}
