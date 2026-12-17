package com.booth.trade.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.booth.trade.entity.TradeOrder;
import lombok.Data;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public interface TradeOrderMapper extends BaseMapper<TradeOrder> {

    @Select("SELECT * FROM trade_order WHERE order_sn = #{orderSn} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    TradeOrder selectByOrderSnForUpdate(@Param("orderSn") String orderSn);

    @Select("SELECT status, COUNT(*) AS cnt FROM trade_order GROUP BY status")
    List<StatusCountRow> countByStatus();

    @Select("SELECT DATE_FORMAT(create_time, '%Y-%m-%d') AS day, COUNT(*) AS orderCount, COALESCE(SUM(pay_amount), 0) AS paidAmount FROM trade_order WHERE status IN (1, 2, 3) AND create_time >= #{since} GROUP BY DATE_FORMAT(create_time, '%Y-%m-%d') ORDER BY day ASC")
    List<DailyPaidRow> dailyPaidStats(@Param("since") LocalDateTime since);

    @Data
    class StatusCountRow {
        private Integer status;
        private Long cnt;
    }

    @Data
    class DailyPaidRow {
        private String day;
        private Long orderCount;
        private BigDecimal paidAmount;
    }
}
