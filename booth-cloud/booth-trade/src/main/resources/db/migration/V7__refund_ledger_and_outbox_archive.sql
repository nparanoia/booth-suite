CREATE TABLE payment_refund_record
(
    id                BIGINT         NOT NULL AUTO_INCREMENT,
    refund_no         VARCHAR(64)    NOT NULL COMMENT '幂等退款单号，对应渠道 out_request_no，如 CLOSE-{orderSn} / RET-{returnApplyId}',
    order_sn          VARCHAR(32)    NOT NULL,
    payment_record_id BIGINT         NOT NULL,
    biz_type          VARCHAR(16)    NOT NULL COMMENT 'CLOSE_AFTER_PAY / RETURN',
    biz_id            VARCHAR(64)    NOT NULL COMMENT 'orderSn 或 returnApplyId',
    amount            DECIMAL(12, 2) NOT NULL,
    reason            VARCHAR(200)            DEFAULT NULL,
    status            TINYINT        NOT NULL DEFAULT 0 COMMENT '0处理中 1已成功 2已失败',
    channel_refund_no VARCHAR(64)             DEFAULT NULL,
    last_error        VARCHAR(500)            DEFAULT NULL,
    operator_id       BIGINT                  DEFAULT NULL,
    create_time       DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    update_time       DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_refund_no (refund_no),
    KEY idx_order_sn (order_sn),
    KEY idx_payment_status (payment_record_id, status),
    KEY idx_status_time (status, update_time)
) ENGINE = InnoDB COMMENT ='原路退款流水（独立幂等与状态追踪）';

CREATE TABLE local_message_archive
(
    id              BIGINT       NOT NULL,
    message_id      VARCHAR(64)  NOT NULL,
    biz_type        VARCHAR(32)  NOT NULL,
    biz_key         VARCHAR(64)  NOT NULL,
    exchange        VARCHAR(128) NOT NULL,
    routing_key     VARCHAR(128) NOT NULL,
    payload         JSON         NOT NULL,
    delay_ms        BIGINT       NOT NULL DEFAULT 0,
    status          TINYINT      NOT NULL DEFAULT 1 COMMENT '1已确认',
    retry_count     INT          NOT NULL DEFAULT 0,
    next_retry_time DATETIME(3)  NOT NULL,
    last_error      VARCHAR(500)          DEFAULT NULL,
    create_time     DATETIME(3)  NOT NULL,
    update_time     DATETIME(3)  NOT NULL,
    archived_time   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_message_id (message_id),
    KEY idx_archived_time (archived_time)
) ENGINE = InnoDB COMMENT ='本地消息归档表';

ALTER TABLE member_coupon
    ADD KEY idx_status_lock_time (status, lock_time);
