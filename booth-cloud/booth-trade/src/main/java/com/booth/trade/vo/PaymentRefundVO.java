package com.booth.trade.vo;

import com.booth.trade.enums.PaymentStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record PaymentRefundVO(
        Long id,
        String orderSn,
        BigDecimal amount,
        BigDecimal refundAmount,
        String channelTradeNo,
        PaymentStatus status,
        LocalDateTime notifyTime,
        LocalDateTime refundTime
) {
}
