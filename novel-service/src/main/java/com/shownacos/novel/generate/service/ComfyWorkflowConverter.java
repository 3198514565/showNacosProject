package com.shownacos.novel.generate.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 把 ComfyUI 保存的界面格式工作流（nodes + links）转成接口格式（class_type + inputs），
 * 并支持把用户文字、尺寸、随机种子注入到工作流里。
 *
 * <p>界面上保存的 JSON 通常带 widgets_values_named（输入名 → 值），转换时优先用它，
 * 没有时退回按 widgets_values 位置顺序取值。</p>
 */
@Component
public class ComfyWorkflowConverter {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 判断是否已经是接口格式（节点值里带 class_type） */
    public boolean isApiFormat(JsonNode root) {
        if (root == null || !root.isObject()) {
            return false;
        }
        Iterator<JsonNode> values = root.elements();
        while (values.hasNext()) {
            if (values.next().has("class_type")) {
                return true;
            }
        }
        return false;
    }

    /** 界面格式 → 接口格式（拿不到节点定义时退回旧逻辑） */
    public Map<String, Object> toApiFormat(JsonNode root) {
        return toApiFormat(root, null);
    }

    /**
     * 界面格式 → 接口格式。
     * <p>
     * 新版 ComfyUI 导出的工作流把参数只放在 {@code widgets_values} 里，节点的 {@code inputs}
     * 里没有这些输入项，必须借助 {@code /object_info} 的节点定义，把值按顺序对回输入名，
     * 否则 ComfyUI 会报「Required input is missing: unet_name」之类的校验错误。
     * </p>
     */
    public Map<String, Object> toApiFormat(JsonNode root, JsonNode objectInfo) {
        Map<Integer, int[]> links = new HashMap<>();
        for (JsonNode link : root.path("links")) {
            if (link.isArray() && link.size() >= 5) {
                links.put(link.get(0).asInt(), new int[]{link.get(1).asInt(), link.get(2).asInt()});
            }
        }
        Map<String, Object> graph = new LinkedHashMap<>();
        for (JsonNode node : root.path("nodes")) {
            int mode = node.path("mode").asInt(0);
            if (mode == 2 || mode == 4) {
                // 2 = 静音，4 = 旁路：都不执行
                continue;
            }
            String type = node.path("type").asText("");
            if (type.isBlank() || isUiOnly(type)) {
                continue;
            }
            Map<String, Object> inputs = new LinkedHashMap<>();
            // 1. 连线输入（model / clip / latent 等）
            for (JsonNode input : node.path("inputs")) {
                String name = input.path("name").asText("");
                if (name.isBlank()) {
                    continue;
                }
                JsonNode link = input.path("link");
                if (link != null && !link.isNull() && !link.isMissingNode()) {
                    int[] origin = links.get(link.asInt(-1));
                    if (origin != null) {
                        inputs.put(name, List.of(String.valueOf(origin[0]), origin[1]));
                    }
                }
            }
            // 2. 参数控件（unet_name / text / width / seed 等）
            applyWidgetValues(node, type, objectInfo, inputs);

            Map<String, Object> apiNode = new LinkedHashMap<>();
            apiNode.put("class_type", type);
            apiNode.put("inputs", inputs);
            graph.put(node.path("id").asText(), apiNode);
        }
        return graph;
    }

    /** 把 widgets_values 中的参数按节点定义映射成输入名 */
    private void applyWidgetValues(JsonNode node, String type, JsonNode objectInfo, Map<String, Object> inputs) {
        JsonNode named = node.path("widgets_values_named");
        JsonNode positional = node.path("widgets_values");
        boolean useNamed = named.isObject() && !named.isEmpty();
        List<WidgetSlot> slots = widgetSlots(node, type, objectInfo);
        int index = 0;
        for (WidgetSlot slot : slots) {
            Object value = null;
            boolean hasValue = false;
            if (useNamed) {
                if (named.has(slot.name())) {
                    value = toJava(named.get(slot.name()));
                    hasValue = true;
                }
            } else if (positional.isArray() && index < positional.size()) {
                value = toJava(positional.get(index));
                hasValue = true;
            }
            if (!useNamed) {
                index++;
                // seed / noise_seed 后面还有一个「生成后控制」下拉，占一个位置
                if (slot.controlAfterGenerate()) {
                    index++;
                }
            }
            if (hasValue && value != null && !inputs.containsKey(slot.name())) {
                inputs.put(slot.name(), value);
            }
        }
    }

    private record WidgetSlot(String name, boolean controlAfterGenerate) {
    }

    /** 参数控件顺序：优先用 /object_info 的节点定义，拿不到时退回节点自带的 widget 描述 */
    private List<WidgetSlot> widgetSlots(JsonNode node, String type, JsonNode objectInfo) {
        List<WidgetSlot> slots = new ArrayList<>();
        if (objectInfo != null && objectInfo.has(type)) {
            JsonNode definition = objectInfo.path(type).path("input");
            collectWidgetSlots(definition.path("required"), slots);
            collectWidgetSlots(definition.path("optional"), slots);
            if (!slots.isEmpty()) {
                return slots;
            }
        }
        for (JsonNode input : node.path("inputs")) {
            if (input.has("widget")) {
                String name = input.path("name").asText("");
                if (!name.isBlank()) {
                    slots.add(new WidgetSlot(name, false));
                }
            }
        }
        return slots;
    }

    private void collectWidgetSlots(JsonNode section, List<WidgetSlot> slots) {
        if (section == null || !section.isObject()) {
            return;
        }
        Iterator<Map.Entry<String, JsonNode>> fields = section.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            JsonNode spec = entry.getValue();
            if (!isWidgetSpec(spec)) {
                continue;
            }
            JsonNode options = spec.isArray() && spec.size() > 1 ? spec.get(1) : null;
            boolean control = options != null && options.path("control_after_generate").asBoolean(false);
            slots.add(new WidgetSlot(entry.getKey(), control));
        }
    }

    /** 组合框 / INT / FLOAT / STRING / BOOLEAN 是界面上的参数控件，其余类型都是连线端口 */
    private boolean isWidgetSpec(JsonNode spec) {
        if (spec == null || spec.isNull()) {
            return false;
        }
        // 新版本组合框：{"value": [...], "Count": n}
        if (spec.isObject()) {
            return spec.path("value").isArray();
        }
        if (!spec.isArray() || spec.isEmpty()) {
            return false;
        }
        JsonNode head = spec.get(0);
        if (head.isArray()) {
            return true;
        }
        if (head.isObject()) {
            return head.path("value").isArray();
        }
        if (!head.isTextual()) {
            return false;
        }
        String kind = head.asText();
        if ("COMBO".equals(kind)) {
            return true;
        }
        if (!"INT".equals(kind) && !"FLOAT".equals(kind) && !"STRING".equals(kind) && !"BOOLEAN".equals(kind)) {
            return false;
        }
        JsonNode options = spec.size() > 1 ? spec.get(1) : null;
        return options == null || !options.path("forceInput").asBoolean(false);
    }

    /** 工作流输出类型：image / video */
    public String kindOf(JsonNode root) {
        for (JsonNode node : root.path("nodes")) {
            String type = node.path("type").asText("");
            if (isVideoOutput(type)) {
                return "video";
            }
        }
        return "image";
    }

    /** 是否需要输入图片（img2img / img2video） */
    public boolean needsImage(JsonNode root) {
        for (JsonNode node : root.path("nodes")) {
            String type = node.path("type").asText("");
            if (type.toLowerCase(Locale.ROOT).contains("loadimage")) {
                return true;
            }
        }
        return false;
    }

    public int nodeCount(JsonNode root) {
        return root.path("nodes").size();
    }

    /**
     * 注入用户内容：正向提示词、负面词、随机种子、尺寸、文件名前缀。
     * 只改工作流里已有的字段，不新增节点，避免破坏作者的工作流结构。
     */
    public void inject(Map<String, Object> graph, String text, String negative, int width, int height,
                       int frames, long seed, String imageName, Double denoise) {
        applyText(graph, text);
        applyNegative(graph, negative);
        for (Map.Entry<String, Object> entry : graph.entrySet()) {
            Map<String, Object> inputs = inputsOf(graph, entry.getKey());
            if (inputs == null) {
                continue;
            }
            if (inputs.containsKey("seed")) {
                inputs.put("seed", seed);
            }
            if (inputs.containsKey("noise_seed")) {
                inputs.put("noise_seed", seed);
            }
            if (width > 0 && inputs.containsKey("width")) {
                inputs.put("width", width);
            }
            if (height > 0 && inputs.containsKey("height")) {
                inputs.put("height", height);
            }
            if (frames > 0 && inputs.containsKey("length")) {
                inputs.put("length", frames);
            }
            // 重绘幅度只在有输入图片（img2img / img2video）时覆盖，文生图工作流的 denoise 必须保持 1
            if (imageName != null && denoise != null && inputs.get("denoise") instanceof Number) {
                inputs.put("denoise", denoise);
            }
            if (inputs.containsKey("filename_prefix")) {
                inputs.put("filename_prefix", "shownacos-gen");
            }
            if (imageName != null && inputs.containsKey("image")) {
                inputs.put("image", imageName);
            }
        }
    }

    /** 从采样器 / 引导器的 positive 链路回溯找到文本节点，写入提示词 */
    private void applyText(Map<String, Object> graph, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        for (String id : new ArrayList<>(graph.keySet())) {
            Map<String, Object> inputs = inputsOf(graph, id);
            if (inputs == null) {
                continue;
            }
            Object positive = inputs.get("positive");
            if (positive instanceof List<?> link && link.size() == 2) {
                String textNode = findTextNode(graph, link, new HashSet<>());
                if (textNode != null) {
                    inputsOf(graph, textNode).put("text", text);
                    return;
                }
            }
        }
        // 找不到正向链路时，退回第一个带 text 的节点（通常是 CLIPTextEncode）
        for (String id : graph.keySet()) {
            Map<String, Object> inputs = inputsOf(graph, id);
            if (inputs != null && inputs.get("text") instanceof String) {
                inputs.put("text", text);
                return;
            }
        }
    }

    /** 把全局负面词写进负向链路；和正向共用同一个文本节点时不动，避免把提示词覆盖掉 */
    private void applyNegative(Map<String, Object> graph, String negative) {
        if (negative == null || negative.isBlank()) {
            return;
        }
        String positiveNode = null;
        String negativeNode = null;
        for (String id : new ArrayList<>(graph.keySet())) {
            Map<String, Object> inputs = inputsOf(graph, id);
            if (inputs == null) {
                continue;
            }
            if (positiveNode == null && inputs.get("positive") instanceof List<?> link && link.size() == 2) {
                positiveNode = findTextNode(graph, link, new HashSet<>());
            }
            if (negativeNode == null && inputs.get("negative") instanceof List<?> link && link.size() == 2) {
                negativeNode = findTextNode(graph, link, new HashSet<>());
            }
        }
        if (negativeNode == null || negativeNode.equals(positiveNode)) {
            return;
        }
        Map<String, Object> target = inputsOf(graph, negativeNode);
        if (target != null) {
            target.put("text", negative);
        }
    }

    private String findTextNode(Map<String, Object> graph, List<?> link, Set<String> visited) {
        String id = String.valueOf(link.get(0));
        if (!visited.add(id)) {
            return null;
        }
        Map<String, Object> inputs = inputsOf(graph, id);
        if (inputs == null) {
            return null;
        }
        if (inputs.get("text") instanceof String) {
            return id;
        }
        for (Object value : inputs.values()) {
            if (value instanceof List<?> nested && nested.size() == 2 && nested.get(0) instanceof String) {
                String found = findTextNode(graph, nested, visited);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> inputsOf(Map<String, Object> graph, String id) {
        Object node = graph.get(id);
        if (node instanceof Map<?, ?> map) {
            Object inputs = map.get("inputs");
            if (inputs instanceof Map<?, ?> inputMap) {
                return (Map<String, Object>) inputMap;
            }
        }
        return null;
    }

    private boolean isVideoOutput(String type) {
        String lower = type.toLowerCase(Locale.ROOT);
        return lower.contains("savevideo") || lower.contains("savewebm") || lower.contains("saveanimated")
                || lower.contains("videocombine");
    }

    private boolean isUiOnly(String type) {
        return "Note".equals(type) || "MarkdownNote".equals(type) || "Reroute".equals(type)
                || "PrimitiveNode".equals(type);
    }

    private Object toJava(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isInt()) {
            return node.asInt();
        }
        if (node.isLong()) {
            return node.asLong();
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isArray()) {
            List<Object> values = new ArrayList<>();
            for (JsonNode item : node) {
                values.add(toJava(item));
            }
            return values;
        }
        return objectMapper.convertValue(node, Object.class);
    }
}
