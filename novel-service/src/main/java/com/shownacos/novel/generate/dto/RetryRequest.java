package com.shownacos.novel.generate.dto;

import lombok.Data;

import java.util.List;

/**
 * 重试任务里的失败段。indexes 为空表示重试全部失败段。
 */
@Data
public class RetryRequest {

    /** 指定段号（从 1 开始）；不传表示所有失败段 */
    private List<Integer> indexes;

    /**
     * 是否换一个随机种子：默认换（否则同样的提示词 + 同样的种子会得到完全一样的图，
     * 对「提示词触发了审核失败」这种情况重试没有意义）。传 false 可复现原来那张。
     */
    private Boolean newSeed;
}
