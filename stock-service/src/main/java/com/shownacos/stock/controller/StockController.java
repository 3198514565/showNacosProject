package com.shownacos.stock.controller;

import com.shownacos.common.result.Result;
import com.shownacos.stock.service.StockService;
import com.shownacos.stock.vo.StockVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "库存查询")
@RestController
@RequestMapping("/api/stocks")
@RequiredArgsConstructor
public class StockController {

    private final StockService stockService;

    @Operation(summary = "商品库存列表")
    @GetMapping
    public Result<List<StockVO>> list() {
        return Result.success(stockService.listAll());
    }

    @Operation(summary = "查询单个商品库存（走 Redis 缓存）")
    @GetMapping("/{productId}")
    public Result<StockVO> detail(@PathVariable Long productId) {
        return Result.success(stockService.detail(productId));
    }
}
