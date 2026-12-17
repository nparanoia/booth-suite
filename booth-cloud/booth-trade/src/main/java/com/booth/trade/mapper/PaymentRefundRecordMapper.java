package com.booth.trade.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.booth.trade.entity.PaymentRefundRecord;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;

public interface PaymentRefundRecordMapper extends BaseMapper<PaymentRefundRecord> {

    @Select("SELECT * FROM payment_refund_record WHERE refund_no = #{refundNo} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    PaymentRefundRecord selectByRefundNoForUpdate(@Param("refundNo") String refundNo);

    @Select("SELECT COALESCE(SUM(amount), 0) FROM payment_refund_record WHERE payment_record_id = #{paymentRecordId} AND status = 0")
    BigDecimal sumProcessingAmount(@Param("paymentRecordId") Long paymentRecordId);
}
