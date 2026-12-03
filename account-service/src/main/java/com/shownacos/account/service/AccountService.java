package com.shownacos.account.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.shownacos.account.entity.Account;
import com.shownacos.account.mapper.AccountMapper;
import com.shownacos.account.vo.AccountVO;
import com.shownacos.common.dto.AccountDeductResult;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class AccountService {

    private final AccountMapper accountMapper;

    public List<AccountVO> listAll() {
        return accountMapper.selectList(Wrappers.<Account>lambdaQuery().orderByAsc(Account::getUserId))
                .stream()
                .map(account -> new AccountVO(account.getUserId(), account.getUserName(), account.getBalance()))
                .toList();
    }

    public AccountVO detail(Long userId) {
        Account account = getByUserId(userId);
        return new AccountVO(account.getUserId(), account.getUserName(), account.getBalance());
    }

    /**
     * 余额扣减（Seata 分支事务入口）。
     */
    public AccountDeductResult deduct(Long userId, BigDecimal amount) {
        int rows = accountMapper.deductBalance(userId, amount);
        if (rows == 0) {
            // 可能是账户不存在，也可能是余额不足，这里统一提示余额不足并补充账户存在性判断
            Account account = accountMapper.selectOne(
                    Wrappers.<Account>lambdaQuery().eq(Account::getUserId, userId));
            if (account == null) {
                throw new BusinessException(ResultCode.NOT_FOUND, "账户不存在: " + userId);
            }
            throw new BusinessException(ResultCode.ACCOUNT_NOT_ENOUGH,
                    "账户余额不足，当前余额: " + account.getBalance());
        }
        Account account = getByUserId(userId);
        log.info("余额扣减成功: userId={}, amount={}, balance={}", userId, amount, account.getBalance());
        return new AccountDeductResult(userId, amount, account.getBalance());
    }

    private Account getByUserId(Long userId) {
        Account account = accountMapper.selectOne(Wrappers.<Account>lambdaQuery().eq(Account::getUserId, userId));
        if (account == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "账户不存在: " + userId);
        }
        return account;
    }
}
