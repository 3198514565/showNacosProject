package com.shownacos.novel.media.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 授权漫画靶场章节下载请求。
 */
@Data
public class ComicLabDownloadRequest {

    @NotBlank(message = "作品地址不能为空")
    private String url;

    @NotEmpty(message = "请至少选择一个章节")
    @Size(max = 200, message = "单次最多下载 200 个章节")
    private List<@NotNull(message = "章节 ID 不能为空") @Positive(message = "章节 ID 无效") Long> chapterIds;
}
