package com.shownacos.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shownacos.account.entity.Account;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

public interface AccountMapper extends BaseMapper<Account> {

    /**
     * 条件扣款：余额充足才更新，返回影响行数用于判断扣款是否成功。
     */
    @Update("UPDATE t_account SET balance = balance - #{amount}, update_time = NOW() " +
            "WHERE user_id = #{userId} AND balance >= #{amount}")
    int deductBalance(@Param("userId") Long userId, @Param("amount") BigDecimal amount);
}
