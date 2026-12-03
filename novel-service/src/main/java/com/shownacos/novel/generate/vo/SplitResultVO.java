package com.shownacos.novel.generate.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 分段预览结果。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SplitResultVO {

    /** 段数 = 预计生成的图片 / 视频数量 */
    private int count;

    private List<String> segments;
}
