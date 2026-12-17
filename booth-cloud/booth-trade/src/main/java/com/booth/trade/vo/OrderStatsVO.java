package com.booth.trade.vo;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public record OrderStatsVO(
        long totalCount,
        Map<String, Long> statusCounts,
        BigDecimal paidAmount,
        List<DailyStat> daily) {

    public record DailyStat(String date, long orderCount, BigDecimal paidAmount) {
    }
}
