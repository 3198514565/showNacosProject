package com.shownacos.novel.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 抓取相关参数，均可通过 application.yml / 环境变量调整。
 */
@Data
@Component
@ConfigurationProperties(prefix = "novel.crawl")
public class NovelCrawlProperties {

    /** 单次请求超时（毫秒） */
    private int timeoutMs = 10000;

    /** 章节正文抓取并发数 */
    private int concurrency = 4;

    /** 每次请求之间的间隔（毫秒），避免给目标站点造成压力 */
    private int requestIntervalMs = 150;

    /** 单本小说允许导入的最大章节数 */
    private int maxChapters = 2000;

    /** 是否允许抓取内网 / 本机地址，仅本地联调时开启 */
    private boolean allowPrivate = false;

    /** 导入结果中最多保留的失败明细条数 */
    private int maxErrors = 20;

    /** 请求 UA */
    private String userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";
}
