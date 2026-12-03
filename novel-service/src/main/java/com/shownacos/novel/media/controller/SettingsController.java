package com.shownacos.novel.media.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.shownacos.common.result.Result;
import com.shownacos.novel.media.service.UserSettingsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 用户设置：主题、提示词库、搜索模板、站点收藏等。
 * <p>
 * 这些数据原先只存在浏览器 localStorage，清缓存 / 换浏览器就没了，
 * 现在统一由服务端保存，前端只负责展示与提交。
 */
@Tag(name = "用户设置")
@RestController
@RequestMapping("/api/settings")
@RequiredArgsConstructor
public class SettingsController {

    private final UserSettingsService userSettingsService;

    @Operation(summary = "获取全部设置", description = "前端启动时一次拿全，减少首屏请求")
    @GetMapping
    public Result<Map<String, JsonNode>> all() {
        return Result.success(userSettingsService.all());
    }

    @Operation(summary = "读取单个设置", description = "不存在时 data 为 null")
    @GetMapping("/{key}")
    public Result<JsonNode> get(@PathVariable String key) {
        return Result.success(userSettingsService.get(key));
    }

    @Operation(summary = "保存单个设置", description = "服务端落盘，刷新 / 换浏览器都能读到")
    @PutMapping("/{key}")
    public Result<Void> put(@PathVariable String key, @RequestBody JsonNode value) {
        userSettingsService.put(key, value);
        return Result.success(null);
    }
}
