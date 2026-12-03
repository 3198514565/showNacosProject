package com.shownacos.novel.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 按分类浏览书籍：传入分类页地址。
 */
@Data
public class CategoryBooksRequest {

    @NotBlank(message = "分类地址不能为空")
    private String url;

    /** 可选：返回数量上限，默认 60 */
    private Integer limit;
}
