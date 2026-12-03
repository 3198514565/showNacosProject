package com.shownacos.novel.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 站点导航里的一个小说分类。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SiteCategoryVO {

    private String name;

    private String url;
}
