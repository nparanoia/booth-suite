package com.booth.trade.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.booth.trade.entity.PaymentRecord;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface PaymentRecordMapper extends BaseMapper<PaymentRecord> {

    @Select("SELECT * FROM payment_record WHERE order_sn = #{orderSn} AND pay_type = #{payType} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    PaymentRecord selectByOrderSnAndPayTypeForUpdate(@Param("orderSn") String orderSn, @Param("payType") int payType);

    @Select("SELECT * FROM payment_record WHERE id = #{id} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE)
    PaymentRecord selectByIdForUpdate(@Param("id") Long id);
}
