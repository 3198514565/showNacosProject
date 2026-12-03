package com.shownacos.stock.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.shownacos.stock.entity.Stock;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface StockMapper extends BaseMapper<Stock> {

    /**
     * 条件扣减：库存充足时才更新，返回影响行数用于判断是否扣减成功。
     * 该 SQL 由 Seata 数据源代理拦截并生成 undo_log，失败时自动回滚。
     */
    @Update("UPDATE t_stock SET stock = stock - #{quantity}, update_time = NOW() " +
            "WHERE product_id = #{productId} AND stock >= #{quantity}")
    int deductStock(@Param("productId") Long productId, @Param("quantity") Integer quantity);
}
