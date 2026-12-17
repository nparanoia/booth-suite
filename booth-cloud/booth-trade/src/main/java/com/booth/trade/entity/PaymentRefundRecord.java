package com.booth.trade.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.booth.common.mybatis.entity.BaseEntity;
import com.booth.trade.enums.RefundStatus;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter
@Setter
@TableName("payment_refund_record")
public class PaymentRefundRecord extends BaseEntity {

    private String refundNo;
    private String orderSn;
    private Long paymentRecordId;
    private String bizType;
    private String bizId;
    private BigDecimal amount;
    private String reason;
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private RefundStatus status;
    private String channelRefundNo;
    private String lastError;
    private Long operatorId;
}
