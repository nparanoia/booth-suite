package com.booth.trade.pay;

import com.booth.trade.entity.TradeOrder;

import java.math.BigDecimal;

public interface PaymentGateway {

    String createPay(TradeOrder order);

    String refund(String orderSn, String outRequestNo, BigDecimal amount, String reason);
}
