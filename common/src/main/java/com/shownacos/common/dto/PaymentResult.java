package com.shownacos.common.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PaymentResult {

    private String paymentNo;

    private String orderNo;

    private BigDecimal amount;

    /** 支付状态：SUCCESS / FAILED */
    private String status;
}
