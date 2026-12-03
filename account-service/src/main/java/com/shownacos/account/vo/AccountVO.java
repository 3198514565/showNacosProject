package com.shownacos.account.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class AccountVO {

    private Long userId;

    private String userName;

    private BigDecimal balance;
}
