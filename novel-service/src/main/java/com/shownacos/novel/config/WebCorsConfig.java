package com.shownacos.novel.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 前后端分离部署时的跨域配置，多个来源用英文逗号分隔。
 * <p>
 * 项目里**只能有这一份** CORS 配置：以前还有一个 {@code CorsConfig} 把 {@code /**} 全部放开，
 * 两份配置的优先级取决于加载顺序，导致「设置保存偶尔 403」这种很难查的问题。
 * </p>
 */
@Configuration
public class WebCorsConfig implements WebMvcConfigurer {

    @Value("${app.cors.allowed-origins:http://localhost:*,http://127.0.0.1:*}")
    private String[] allowedOrigins;

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns(allowedOrigins)
                // 浏览器对同源 PUT 也会带 Origin，方法没登记会被 CORS 直接拦成 403；
                // 设置 / 角色 / 词库的保存都走 PUT，缺了它所有“新增”都会看起来保存成功但没落盘。
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("Content-Disposition")
                .maxAge(3600);
    }
}
