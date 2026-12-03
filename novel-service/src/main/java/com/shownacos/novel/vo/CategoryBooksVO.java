package com.shownacos.novel.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 分类页书籍列表。
 */
@Data
public class CategoryBooksVO {

    private String categoryUrl;

    private Integer total;

    /** 下一页地址，没有则为空 */
    private String nextPageUrl;

    private List<NovelSearchItemVO> items = new ArrayList<>();
}
