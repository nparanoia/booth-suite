ALTER TABLE member_integration_log
    ADD COLUMN reconciled TINYINT NOT NULL DEFAULT 0 COMMENT '对账完成标记：0未终态 1已确认或已退回' AFTER note,
    ADD KEY idx_reconcile_scan (biz_type, reconciled, id);

UPDATE member_integration_log d
    JOIN member_integration_log r
      ON r.biz_no = d.biz_no AND r.biz_type IN ('ORDER_REFUND', 'ORDER_ABORT')
SET d.reconciled = 1
WHERE d.biz_type = 'ORDER_DEDUCT';
