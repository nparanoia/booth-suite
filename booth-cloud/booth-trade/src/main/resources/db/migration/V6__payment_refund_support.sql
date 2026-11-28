-- 支持退款金额/时间记录，并增加状态 4（已退款）。
ALTER TABLE payment_record
    ADD COLUMN refund_amount DECIMAL(12, 2) NOT NULL DEFAULT 0 COMMENT '累计已退金额' AFTER amount,
    ADD COLUMN refund_time DATETIME(3) DEFAULT NULL COMMENT '最近一次退款时间' AFTER notify_time,
    MODIFY COLUMN status TINYINT NOT NULL DEFAULT 0 COMMENT '0待支付 1支付成功 2已关闭 3关闭后到账待退款 4已退款';
