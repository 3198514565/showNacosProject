package com.shownacos.novel.generate.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 极简分段：只认 "---" (3个及以上减号)。
 */
@Service
public class TextSegmentService {

    public List<String> split(String raw, int expected, int maxSegments) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }

        // 如果明确选择了 1 段，直接返回原文
        if (expected == 1) {
            return List.of(raw.trim());
        }

        // 把所有的 \r\n 换成 \n
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');

        // 核心正则：匹配 3 个及以上的减号，前后允许有空格或换行
        // 这样不管你打 ------------ 还是 --- 还是 - - -，都能精准切分
        String[] parts = text.split("\\s*[-]{3,}\\s*");

        List<String> result = new ArrayList<>();
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }

        return result.isEmpty() ? List.of(text.trim()) : result;
    }
}