package com.shownacos.novel.generate.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.shownacos.novel.generate.vo.WorkflowRequirementVO;
import com.shownacos.novel.generate.vo.WorkflowRequirementVO.Field;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 分析工作流「需要什么」：输入图片、提示词、尺寸、种子、重绘幅度、帧数，
 * 以及本机缺不缺工作流里引用的模型。
 *
 * <p>分析对象是转好的接口格式图（class_type + inputs），所以界面格式和 API 格式都能看。</p>
 */
@Component
@RequiredArgsConstructor
public class WorkflowRequirementAnalyzer {

    /** 展示顺序，前端按这个顺序排表单 */
    private static final List<String> FIELD_ORDER = List.of(
            "image", "text", "negative", "width", "height", "denoise", "seed", "steps", "cfg", "frames", "fps");

    /** 工作流里引用模型文件的输入名 */
    private static final List<String> MODEL_FIELDS = List.of(
            "ckpt_name", "unet_name", "vae_name", "clip_name", "clip_name1", "clip_name2", "clip_name3",
            "lora_name", "control_net_name", "upscale_model_name", "style_model_name", "gligen_name");

    /** 能产出文件、结果才算成功的节点 */
    private static final List<String> SAVE_NODES = List.of(
            "saveimage", "savevideo", "savewebm", "saveanimated", "videocombine");

    private final ComfyUIClient client;

    public WorkflowRequirementVO analyze(Map<String, Object> graph, JsonNode objectInfo) {
        WorkflowRequirementVO vo = new WorkflowRequirementVO();
        Map<String, Field> fields = new LinkedHashMap<>();
        Set<String> notes = new HashSet<>();
        Set<String> missing = new HashSet<>();

        String positiveNode = null;
        String negativeNode = null;
        String imageNode = null;
        String imageField = null;
        boolean imageLinked = false;
        String sizeNode = null;
        boolean videoOutput = false;
        boolean saveOutput = false;

        for (Map.Entry<String, Object> entry : graph.entrySet()) {
            String id = entry.getKey();
            String classType = classType(entry.getValue());
            Map<String, Object> inputs = inputsOf(entry.getValue());
            if (classType == null || inputs == null) {
                continue;
            }
            String lower = classType.toLowerCase(Locale.ROOT);

            if (positiveNode == null) {
                positiveNode = textNodeOf(graph, inputs.get("positive"));
            }
            if (negativeNode == null) {
                negativeNode = textNodeOf(graph, inputs.get("negative"));
            }

            if (imageNode == null && (lower.contains("loadimage") || lower.contains("loadvideo"))) {
                imageNode = id;
                imageField = inputs.containsKey("image") ? "image" : null;
                imageLinked = imageField == null || !(inputs.get(imageField) instanceof String);
            }

            if (sizeNode == null && inputs.get("width") instanceof Number && inputs.get("height") instanceof Number) {
                sizeNode = id;
            }

            if (SAVE_NODES.stream().anyMatch(lower::contains)) {
                saveOutput = true;
                if (lower.contains("video") || lower.contains("webm") || lower.contains("animated")) {
                    videoOutput = true;
                }
            }

            collectNumbers(fields, id, inputs);
            checkModels(id, classType, inputs, objectInfo, missing, notes);
        }

        // 参考图
        if (imageNode != null) {
            Field field = new Field();
            field.setKey("image");
            field.setLabel(videoOutput ? "输入图片 / 视频" : "参考图");
            field.setType("image");
            field.setRequired(true);
            field.setNode(imageNode);
            field.setField(imageField);
            fields.put("image", field);
            if (imageLinked) {
                notes.add("参考图接的是工作流内部节点，上传的图片不会生效");
            }
        }

        // 提示词
        if (positiveNode != null) {
            Field field = new Field();
            field.setKey("text");
            field.setLabel("提示词");
            field.setType("text");
            field.setRequired(true);
            field.setNode(positiveNode);
            field.setField("text");
            fields.put("text", field);
        } else {
            notes.add("这个工作流没有可写入文字的节点，输入框里的文字不会生效");
        }

        // 负面词：和正向共用同一个文本节点时不显示
        if (negativeNode != null && !negativeNode.equals(positiveNode)) {
            Field field = new Field();
            field.setKey("negative");
            field.setLabel("负面词");
            field.setType("text");
            field.setRequired(false);
            field.setNode(negativeNode);
            field.setField("text");
            fields.put("negative", field);
        }

        // 尺寸
        if (sizeNode != null) {
            Map<String, Object> sizeInputs = inputsOf(graph.get(sizeNode));
            fields.put("width", number(sizeNode, "width", "宽度", "int", sizeInputs, 256d, 2048d, 8d));
            fields.put("height", number(sizeNode, "height", "高度", "int", sizeInputs, 256d, 2048d, 8d));
        }

        if (!saveOutput) {
            notes.add("工作流里没有保存图片 / 视频的节点，执行后可能不会产出文件");
        }
        if (objectInfo == null) {
            notes.add("暂时读不到 ComfyUI 节点定义，模型是否齐全无法检查");
        }

        vo.setFields(order(fields));
        vo.setNotes(new ArrayList<>(notes));
        vo.setMissingModels(new ArrayList<>(missing));
        vo.setNeedsImage(imageNode != null);
        vo.setKind(videoOutput ? "video" : "image");
        return vo;
    }

    /** 扫描采样 / 潜空间节点里的数值参数 */
    private void collectNumbers(Map<String, Field> fields, String nodeId, Map<String, Object> inputs) {
        if (inputs.get("seed") instanceof Number) {
            fields.putIfAbsent("seed", number(nodeId, "seed", "种子", "seed", inputs, null, null, 1d));
        } else if (inputs.get("noise_seed") instanceof Number) {
            Field field = number(nodeId, "seed", "种子", "seed", inputs, null, null, 1d);
            field.setField("noise_seed");
            fields.putIfAbsent("seed", field);
        }
        if (inputs.get("steps") instanceof Number) {
            fields.putIfAbsent("steps", number(nodeId, "steps", "步数", "int", inputs, 1d, 150d, 1d));
        }
        if (inputs.get("cfg") instanceof Number) {
            fields.putIfAbsent("cfg", number(nodeId, "cfg", "CFG", "float", inputs, 0d, 30d, 0.1d));
        }
        if (inputs.get("denoise") instanceof Number) {
            fields.putIfAbsent("denoise", number(nodeId, "denoise", "重绘幅度", "float", inputs, 0d, 1d, 0.01d));
        }
        for (String name : List.of("length", "frames", "num_frames", "video_frames")) {
            if (inputs.get(name) instanceof Number) {
                Field field = number(nodeId, "frames", "帧数", "int", inputs, 1d, 300d, 1d);
                field.setField(name);
                fields.putIfAbsent("frames", field);
                break;
            }
        }
        for (String name : List.of("frame_rate", "fps")) {
            if (inputs.get(name) instanceof Number) {
                Field field = number(nodeId, "fps", "帧率", "float", inputs, 1d, 60d, 1d);
                field.setField(name);
                fields.putIfAbsent("fps", field);
                break;
            }
        }
    }

    private Field number(String nodeId, String key, String label, String type, Map<String, Object> inputs,
                         Double min, Double max, Double step) {
        Field field = new Field();
        field.setKey(key);
        field.setLabel(label);
        field.setType(type);
        field.setNode(nodeId);
        field.setField(key);
        field.setMin(min);
        field.setMax(max);
        field.setStep(step);
        field.setDefaultValue(inputs == null ? null : inputs.get(key));
        return field;
    }

    /** 模型是否在本机 ComfyUI 的可选值里 */
    private void checkModels(String nodeId, String classType, Map<String, Object> inputs, JsonNode objectInfo,
                            Set<String> missing, Set<String> notes) {
        if (objectInfo == null) {
            return;
        }
        if (objectInfo.isObject() && !objectInfo.isEmpty() && !objectInfo.has(classType)) {
            notes.add("本机 ComfyUI 没有节点 " + classType + "，可能是没装对应的插件");
        }
        for (String field : MODEL_FIELDS) {
            if (!(inputs.get(field) instanceof String value) || value.isBlank()) {
                continue;
            }
            List<String> options;
            try {
                options = client.options(objectInfo, classType, field);
            } catch (Exception e) {
                continue;
            }
            if (!options.isEmpty() && !options.contains(value)) {
                missing.add(classType + " 缺少 " + value + "（节点 " + nodeId + "）");
            }
        }
    }

    private List<Field> order(Map<String, Field> fields) {
        List<Field> result = new ArrayList<>();
        for (String key : FIELD_ORDER) {
            Field field = fields.get(key);
            if (field != null) {
                result.add(field);
            }
        }
        return result;
    }

    /** 沿 positive / negative 连线回溯到带 text 的节点 */
    private String textNodeOf(Map<String, Object> graph, Object link) {
        if (!(link instanceof List<?> pair) || pair.size() != 2) {
            return null;
        }
        return findTextNode(graph, pair, new HashSet<>());
    }

    private String findTextNode(Map<String, Object> graph, List<?> link, Set<String> visited) {
        String id = String.valueOf(link.get(0));
        if (!visited.add(id)) {
            return null;
        }
        Map<String, Object> inputs = inputsOf(graph.get(id));
        if (inputs == null) {
            return null;
        }
        if (inputs.get("text") instanceof String) {
            return id;
        }
        for (Object value : inputs.values()) {
            if (value instanceof List<?> nested && nested.size() == 2 && nested.get(0) instanceof String
                    && nested.get(1) instanceof Number) {
                String found = findTextNode(graph, nested, visited);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private String classType(Object node) {
        if (node instanceof Map<?, ?> map && map.get("class_type") instanceof String type) {
            return type;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> inputsOf(Object node) {
        if (node instanceof Map<?, ?> map && map.get("inputs") instanceof Map<?, ?> inputs) {
            return (Map<String, Object>) inputs;
        }
        return null;
    }
}
