package com.shownacos.novel.generate.prompt;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 本地兜底实现：不依赖任何外部服务，读取图片尺寸与主色调，给出基础提示词。
 */
@Slf4j
@Service
public class LocalFallbackImageToPromptServiceImpl implements ImageToPromptService {

    @Override
    public String extractPrompt(MultipartFile file) {
        List<String> tags = new ArrayList<>(List.of("masterpiece", "best quality", "a photo"));
        try (InputStream in = file.getInputStream()) {
            BufferedImage image = ImageIO.read(in);
            if (image != null) {
                int width = image.getWidth();
                int height = image.getHeight();
                tags.add(width >= height ? "wide shot" : "portrait");
                tags.add(dominantColor(image));
                tags.add(isBright(image) ? "bright lighting" : "dark moody lighting");
            }
        } catch (IOException e) {
            log.warn("本地图片解析失败，返回基础提示词：{}", e.getMessage());
        }
        return String.join(", ", tags);
    }

    /** 采样平均色，映射到最接近的颜色名 */
    private String dominantColor(BufferedImage image) {
        long red = 0;
        long green = 0;
        long blue = 0;
        long count = 0;
        int step = Math.max(1, Math.min(image.getWidth(), image.getHeight()) / 32);
        for (int y = 0; y < image.getHeight(); y += step) {
            for (int x = 0; x < image.getWidth(); x += step) {
                int rgb = image.getRGB(x, y);
                red += (rgb >> 16) & 0xFF;
                green += (rgb >> 8) & 0xFF;
                blue += rgb & 0xFF;
                count++;
            }
        }
        if (count == 0) {
            return "neutral color";
        }
        double r = (double) red / count;
        double g = (double) green / count;
        double b = (double) blue / count;
        double max = Math.max(r, Math.max(g, b));
        double min = Math.min(r, Math.min(g, b));
        if (max < 45) {
            return "black tone";
        }
        if (min > 215) {
            return "white tone";
        }
        if (max - min < 25) {
            return "gray tone";
        }
        if (r >= g && r >= b) {
            return g > r * 0.75 ? "warm orange tone" : "red tone";
        }
        if (g >= r && g >= b) {
            return b > g * 0.8 ? "cool teal tone" : "green tone";
        }
        return r > b * 0.75 ? "purple tone" : "blue tone";
    }

    private boolean isBright(BufferedImage image) {
        long total = 0;
        long count = 0;
        int step = Math.max(1, Math.min(image.getWidth(), image.getHeight()) / 32);
        for (int y = 0; y < image.getHeight(); y += step) {
            for (int x = 0; x < image.getWidth(); x += step) {
                int rgb = image.getRGB(x, y);
                total += ((rgb >> 16) & 0xFF) * 299 + ((rgb >> 8) & 0xFF) * 587 + (rgb & 0xFF) * 114;
                count++;
            }
        }
        return count > 0 && total / count / 1000 >= 128;
    }
}
