package com.shownacos.common.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class StockDeductResult {

    private Long productId;

    private String productName;

    /** 商品单价，供订单服务计算金额 */
    private BigDecimal unitPrice;

    /** 扣减后剩余库存 */
    private Integer remaining;
}
