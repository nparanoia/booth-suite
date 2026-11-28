package com.booth.product.controller.inner;

import com.booth.api.product.dto.OrderSnRequest;
import com.booth.api.product.dto.StockLockRequest;
import com.booth.api.product.dto.StockReleaseRequest;
import com.booth.common.core.result.Result;
import com.booth.product.service.StockInnerService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 实现 {@link com.booth.api.product.StockInnerClient}。
 */
@Hidden
@RestController
@RequestMapping("/inner/stock")
@RequiredArgsConstructor
public class StockInnerController {

    private final StockInnerService stockInnerService;

    @PostMapping("/lock")
    public Result<Void> lock(@Valid @RequestBody StockLockRequest request) {
        stockInnerService.lock(request);
        return Result.ok();
    }

    @PostMapping("/deduct")
    public Result<Void> deduct(@Valid @RequestBody OrderSnRequest request) {
        stockInnerService.deduct(request.orderSn());
        return Result.ok();
    }

    @PostMapping("/release")
    public Result<Void> release(@Valid @RequestBody StockReleaseRequest request) {
        stockInnerService.release(request);
        return Result.ok();
    }
}
