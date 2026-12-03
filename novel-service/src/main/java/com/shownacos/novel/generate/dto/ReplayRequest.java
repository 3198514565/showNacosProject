package com.shownacos.novel.generate.dto;

import lombok.Data;

/**
 * 「再来一张」：按媒体库里保存的生成参数重新提交一次。
 */
@Data
public class ReplayRequest {

    /** image / video */
    private String kind;

    /** 媒体库文件名 */
    private String name;

    /** 是否换随机种子，默认 true；传 false 可以复现同一张图 */
    private Boolean newSeed;
}
