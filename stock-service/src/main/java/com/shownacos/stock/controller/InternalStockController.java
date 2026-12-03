package com.shownacos.stock.controller;

import com.shownacos.common.dto.StockDeductRequest;
import com.shownacos.common.dto.StockDeductResult;
import com.shownacos.common.result.Result;
import com.shownacos.stock.service.StockService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 服务间内部接口：仅供订单服务通过 Feign 调用，网关不对外暴露 /internal/**。
 */
@Tag(name = "库存内部接口")
@RestController
@RequestMapping("/internal/stocks")
@RequiredArgsConstructor
public class InternalStockController {

    private final StockService stockService;

    @Operation(summary = "扣减库存（Seata 分支事务）")
    @PostMapping("/deduct")
    public Result<StockDeductResult> deduct(@Valid @RequestBody StockDeductRequest request) {
        return Result.success(stockService.deduct(request.getProductId(), request.getQuantity()));
    }
}
