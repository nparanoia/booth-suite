package com.booth.product.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.booth.product.entity.StockLockRecord;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

public interface StockLockRecordMapper extends BaseMapper<StockLockRecord> {

    @Select("""
            SELECT DISTINCT order_sn
            FROM stock_lock_record
            WHERE status = #{status}
              AND create_time < #{deadline}
              AND order_sn > #{afterOrderSn}
            ORDER BY order_sn ASC
            LIMIT #{limit}
            """)
    List<String> selectStuckOrderSns(@Param("status") int status,
                                     @Param("deadline") LocalDateTime deadline,
                                     @Param("afterOrderSn") String afterOrderSn,
                                     @Param("limit") int limit);
}
