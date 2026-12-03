package com.shownacos.common.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class AccountDeductResult {

    private Long userId;

    private BigDecimal amount;

    /** 扣款后余额 */
    private BigDecimal balance;
}
