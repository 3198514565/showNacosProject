package com.shownacos.stock.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 库存视图对象。缓存中只存放该对象，避免实体时间字段的序列化歧义。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class StockVO {

    private Long productId;

    private String productName;

    private BigDecimal price;

    private Integer stock;
}
