package com.booth.trade.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.booth.common.core.exception.BizException;
import com.booth.common.core.security.RequestSigner;
import com.booth.trade.entity.PaymentRecord;
import com.booth.trade.entity.PaymentRefundRecord;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.enums.OrderStatus;
import com.booth.trade.enums.PaymentStatus;
import com.booth.trade.enums.RefundStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.PaymentRecordMapper;
import com.booth.trade.mapper.PaymentRefundRecordMapper;
import com.booth.trade.pay.AlipayGateway;
import com.booth.trade.pay.MockPaymentGateway;
import com.booth.trade.pay.PaymentGateway;
import com.booth.trade.support.TradeMetrics;
import com.booth.trade.vo.PaymentRefundVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    public static final int PAY_TYPE_ALIPAY = 1;
    private static final String BIZ_CLOSE_AFTER_PAY = "CLOSE_AFTER_PAY";
    private static final String BIZ_RETURN = "RETURN";
    private static final int QUERY_BATCH_SIZE = 50;
    private static final int QUERY_MAX_BATCHES = 10;
    private static final int STALE_REFUND_SECONDS = 30;

    private final PaymentRecordMapper paymentRecordMapper;
    private final PaymentRefundRecordMapper refundRecordMapper;
    private final OrderLifecycleService lifecycleService;
    private final ObjectProvider<MockPaymentGateway> mockGateway;
    private final ObjectProvider<AlipayGateway> alipayGateway;
    private final RequestSigner requestSigner;
    private final TransactionTemplate transactionTemplate;
    private final TradeMetrics tradeMetrics;

    public String pay(Long memberId, String orderSn) {
        TradeOrder order = lifecycleService.requireMember(memberId, orderSn);
        BizException.throwIf(order.getStatus() != OrderStatus.WAIT_PAY, TradeErrorCode.ORDER_STATUS_CHANGED);
        ensureRecord(order);
        return gateway().createPay(order);
    }

    /**
     * 模拟收银台「确认付款」：仅 mock 渠道可用。真实支付宝走异步 notify，不经过此接口。
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmMockPay(Long memberId, String orderSn) {
        BizException.throwIf(mockGateway.getIfAvailable() == null, TradeErrorCode.PAY_CHANNEL_DISABLED);
        TradeOrder order = lifecycleService.findForUpdate(orderSn);
        BizException.throwIf(order == null || !order.getMemberId().equals(memberId), TradeErrorCode.ORDER_NOT_FOUND);
        BizException.throwIf(order.getStatus() != OrderStatus.WAIT_PAY, TradeErrorCode.ORDER_STATUS_CHANGED);
        String channelTradeNo = "MOCK-" + orderSn;
        String result = handleSuccess(orderSn, order.getPayAmount(), "TRADE_SUCCESS", channelTradeNo, PAY_TYPE_ALIPAY);
        BizException.throwIf(!"success".equals(result), TradeErrorCode.ORDER_STATUS_CHANGED);
    }

    public boolean verifyMock(String orderSn, BigDecimal amount, String tradeStatus, String channelTradeNo, long timestamp, String sign) {
        if (!RequestSigner.withinSkew(timestamp, System.currentTimeMillis() / 1000)) {
            return false;
        }
        String expected = requestSigner.signContent(MockPaymentGateway.content(orderSn, amount, tradeStatus, channelTradeNo, timestamp));
        return RequestSigner.matches(expected, sign);
    }

    /**
     * 先验签和金额，再在一个事务里改支付记录和订单。
     * 通过 FOR UPDATE 当前读规避可重复读快照与 MyBatis 一级缓存导致的并发关单吞款问题。
     */
    @Transactional(rollbackFor = Exception.class)
    public String handleSuccess(String orderSn, BigDecimal amount, String tradeStatus, String channelTradeNo, int payType) {
        if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
            return "success";
        }
        TradeOrder order = lifecycleService.findForUpdate(orderSn);
        if (order == null) {
            return "failure";
        }
        if (amount.compareTo(order.getPayAmount()) != 0) {
            log.warn("支付金额不符，orderSn={}，通知金额={}，订单金额={}", orderSn, amount, order.getPayAmount());
            return "failure";
        }
        PaymentRecord record = ensureRecord(order);
        if (record.getStatus() == PaymentStatus.SUCCESS
                || record.getStatus() == PaymentStatus.REFUND_REQUIRED
                || record.getStatus() == PaymentStatus.REFUNDED) {
            return "success";
        }
        if (order.getStatus() == OrderStatus.CLOSED) {
            markRefundRequired(record, channelTradeNo);
            return "success";
        }
        markSuccess(record, channelTradeNo);
        boolean paid = lifecycleService.markPaid(orderSn, payType);
        if (!paid && lifecycleService.requireForUpdate(orderSn).getStatus() == OrderStatus.CLOSED) {
            markRefundRequired(record, channelTradeNo);
        }
        return "success";
    }

    public void queryPending() {
        AlipayGateway alipay = alipayGateway.getIfAvailable();
        if (alipay == null || mockGateway.getIfAvailable() != null) {
            return;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(5);
        long lastId = 0L;
        for (int batch = 0; batch < QUERY_MAX_BATCHES; batch++) {
            List<PaymentRecord> pending = paymentRecordMapper.selectList(Wrappers.<PaymentRecord>lambdaQuery()
                    .eq(PaymentRecord::getStatus, PaymentStatus.WAIT_PAY)
                    .lt(PaymentRecord::getCreateTime, cutoff)
                    .gt(PaymentRecord::getId, lastId)
                    .orderByAsc(PaymentRecord::getId)
                    .last("LIMIT " + QUERY_BATCH_SIZE));
            if (pending.isEmpty()) {
                break;
            }
            for (PaymentRecord record : pending) {
                lastId = record.getId();
                Optional<AlipayGateway.QueriedPay> queried = alipay.query(record.getOrderSn());
                if (queried.isPresent() && isPaidTradeStatus(queried.get().tradeStatus())) {
                    AlipayGateway.QueriedPay q = queried.get();
                    transactionTemplate.executeWithoutResult(status ->
                            handleSuccess(record.getOrderSn(), q.amount(), q.tradeStatus(), q.channelTradeNo(), PAY_TYPE_ALIPAY));
                    continue;
                }
                if (queried.isEmpty() || "TRADE_CLOSED".equals(queried.get().tradeStatus())) {
                    TradeOrder order = lifecycleService.find(record.getOrderSn());
                    if (order == null || order.getStatus() == OrderStatus.CLOSED) {
                        paymentRecordMapper.update(null, Wrappers.<PaymentRecord>lambdaUpdate()
                                .set(PaymentRecord::getStatus, PaymentStatus.CLOSED)
                                .eq(PaymentRecord::getId, record.getId())
                                .eq(PaymentRecord::getStatus, PaymentStatus.WAIT_PAY));
                    }
                }
            }
            if (pending.size() < QUERY_BATCH_SIZE) {
                break;
            }
        }
    }

    public List<PaymentRefundVO> listRefundRequired() {
        return paymentRecordMapper.selectList(Wrappers.<PaymentRecord>lambdaQuery()
                        .eq(PaymentRecord::getStatus, PaymentStatus.REFUND_REQUIRED)
                        .orderByDesc(PaymentRecord::getId)
                        .last("LIMIT 100"))
                .stream()
                .map(r -> new PaymentRefundVO(
                        r.getId(), r.getOrderSn(), r.getAmount(), r.getRefundAmount(),
                        r.getChannelTradeNo(), r.getStatus(), r.getNotifyTime(), r.getRefundTime()))
                .toList();
    }

    public void refundAfterClose(String orderSn, Long adminId) {
        String refundNo = "CLOSE-" + orderSn;
        String reason = "订单关闭后到账原路退款";
        PreparedRefund prepared = transactionTemplate.execute(status -> prepareCloseRefund(orderSn, refundNo, reason, adminId));
        if (prepared == null || prepared.done()) {
            return;
        }
        String channelRefundNo;
        try {
            channelRefundNo = gateway().refund(orderSn, refundNo, prepared.amount(), reason);
        } catch (RuntimeException e) {
            recordRefundFailure(refundNo, e);
            throw e;
        }
        transactionTemplate.executeWithoutResult(status -> confirmCloseRefund(prepared.paymentRecordId(), refundNo, channelRefundNo));
        tradeMetrics.refundCompleted();
        log.info("关闭后到账原路退款完成，orderSn={}，金额={}，adminId={}", orderSn, prepared.amount(), adminId);
    }

    public void refundForReturn(String orderSn, Long returnApplyId, BigDecimal amount) {
        refundForReturn(orderSn, returnApplyId, amount, null);
    }

    public void refundForReturn(String orderSn, Long returnApplyId, BigDecimal amount, Long operatorId) {
        BizException.throwIf(amount == null || amount.compareTo(BigDecimal.ZERO) <= 0, TradeErrorCode.PAY_REFUND_INVALID);
        String refundNo = "RET-" + returnApplyId;
        String reason = "售后退货退款#" + returnApplyId;
        PreparedRefund prepared = transactionTemplate.execute(
                status -> prepareReturnRefund(orderSn, returnApplyId, refundNo, amount, reason, operatorId));
        if (prepared == null || prepared.done()) {
            return;
        }
        String channelRefundNo;
        try {
            channelRefundNo = gateway().refund(orderSn, refundNo, prepared.amount(), reason);
        } catch (RuntimeException e) {
            recordRefundFailure(refundNo, e);
            throw e;
        }
        transactionTemplate.executeWithoutResult(
                status -> confirmReturnRefund(prepared.paymentRecordId(), refundNo, prepared.amount(), channelRefundNo));
        tradeMetrics.refundCompleted();
        log.info("售后退货原路退款完成，orderSn={}，returnApplyId={}，金额={}", orderSn, returnApplyId, prepared.amount());
    }

    private PreparedRefund prepareCloseRefund(String orderSn, String refundNo, String reason, Long adminId) {
        PaymentRecord record = paymentRecordMapper.selectByOrderSnAndPayTypeForUpdate(orderSn, PAY_TYPE_ALIPAY);
        BizException.throwIf(record == null, TradeErrorCode.ORDER_NOT_FOUND);
        PaymentRefundRecord existing = refundRecordMapper.selectByRefundNoForUpdate(refundNo);
        if (existing != null) {
            if (existing.getStatus() == RefundStatus.SUCCESS) {
                if (record.getStatus() == PaymentStatus.REFUND_REQUIRED) {
                    paymentRecordMapper.update(null, Wrappers.<PaymentRecord>lambdaUpdate()
                            .set(PaymentRecord::getStatus, PaymentStatus.REFUNDED)
                            .setSql("refund_amount = amount")
                            .set(PaymentRecord::getRefundTime, LocalDateTime.now())
                            .eq(PaymentRecord::getId, record.getId())
                            .eq(PaymentRecord::getStatus, PaymentStatus.REFUND_REQUIRED));
                }
                return PreparedRefund.completed();
            }
            if (existing.getStatus() == RefundStatus.PROCESSING) {
                if (!claimStaleProcessing(existing.getId(), adminId)) {
                    throw new BizException(TradeErrorCode.PAY_REFUND_IN_PROGRESS);
                }
                return PreparedRefund.proceed(record.getId(), existing.getAmount());
            }
            BizException.throwIf(record.getStatus() != PaymentStatus.REFUND_REQUIRED, TradeErrorCode.PAY_REFUND_INVALID);
            BigDecimal toRefund = remainingRefundable(record);
            BizException.throwIf(toRefund.compareTo(BigDecimal.ZERO) <= 0, TradeErrorCode.PAY_REFUND_INVALID);
            reopenFailedRefund(existing.getId(), toRefund, adminId);
            return PreparedRefund.proceed(record.getId(), toRefund);
        }
        if (record.getStatus() == PaymentStatus.REFUNDED) {
            return PreparedRefund.completed();
        }
        BizException.throwIf(record.getStatus() != PaymentStatus.REFUND_REQUIRED, TradeErrorCode.PAY_REFUND_INVALID);
        BigDecimal toRefund = remainingRefundable(record);
        BizException.throwIf(toRefund.compareTo(BigDecimal.ZERO) <= 0, TradeErrorCode.PAY_REFUND_INVALID);
        insertProcessingRefund(refundNo, orderSn, record.getId(), BIZ_CLOSE_AFTER_PAY, orderSn, toRefund, reason, adminId);
        return PreparedRefund.proceed(record.getId(), toRefund);
    }

    private void confirmCloseRefund(Long paymentRecordId, String refundNo, String channelRefundNo) {
        // 与 prepareCloseRefund 保持相同锁序（先锁 payment_record 再改 payment_refund_record），避免 InnoDB AB-BA 死锁
        paymentRecordMapper.selectByIdForUpdate(paymentRecordId);
        int updatedRefund = refundRecordMapper.update(null, Wrappers.<PaymentRefundRecord>lambdaUpdate()
                .set(PaymentRefundRecord::getStatus, RefundStatus.SUCCESS)
                .set(PaymentRefundRecord::getChannelRefundNo, channelRefundNo)
                .set(PaymentRefundRecord::getLastError, null)
                .eq(PaymentRefundRecord::getRefundNo, refundNo)
                .eq(PaymentRefundRecord::getStatus, RefundStatus.PROCESSING));
        if (updatedRefund == 0) {
            return;
        }
        int updatedPay = paymentRecordMapper.update(null, Wrappers.<PaymentRecord>lambdaUpdate()
                .set(PaymentRecord::getStatus, PaymentStatus.REFUNDED)
                .setSql("refund_amount = amount")
                .set(PaymentRecord::getRefundTime, LocalDateTime.now())
                .eq(PaymentRecord::getId, paymentRecordId)
                .eq(PaymentRecord::getStatus, PaymentStatus.REFUND_REQUIRED));
        BizException.throwIf(updatedPay == 0, TradeErrorCode.PAY_REFUND_INVALID);
    }

    private PreparedRefund prepareReturnRefund(String orderSn, Long returnApplyId, String refundNo,
                                               BigDecimal amount, String reason, Long operatorId) {
        PaymentRecord record = paymentRecordMapper.selectByOrderSnAndPayTypeForUpdate(orderSn, PAY_TYPE_ALIPAY);
        if (record == null) {
            throw new BizException(TradeErrorCode.PAY_REFUND_INVALID, "未找到支付记录，无法原路退款");
        }
        PaymentRefundRecord existing = refundRecordMapper.selectByRefundNoForUpdate(refundNo);
        if (existing != null) {
            if (existing.getStatus() == RefundStatus.SUCCESS) {
                return PreparedRefund.completed();
            }
            if (existing.getStatus() == RefundStatus.PROCESSING) {
                if (!claimStaleProcessing(existing.getId(), operatorId)) {
                    throw new BizException(TradeErrorCode.PAY_REFUND_IN_PROGRESS);
                }
                return PreparedRefund.proceed(record.getId(), existing.getAmount());
            }
            BizException.throwIf(record.getStatus() != PaymentStatus.SUCCESS, TradeErrorCode.PAY_REFUND_INVALID);
            ensureRefundCapacity(record, amount);
            reopenFailedRefund(existing.getId(), amount, operatorId);
            return PreparedRefund.proceed(record.getId(), amount);
        }
        BizException.throwIf(record.getStatus() != PaymentStatus.SUCCESS, TradeErrorCode.PAY_REFUND_INVALID);
        ensureRefundCapacity(record, amount);
        insertProcessingRefund(refundNo, orderSn, record.getId(), BIZ_RETURN, String.valueOf(returnApplyId),
                amount, reason, operatorId);
        return PreparedRefund.proceed(record.getId(), amount);
    }

    private void confirmReturnRefund(Long paymentRecordId, String refundNo, BigDecimal amount, String channelRefundNo) {
        // 与 prepareReturnRefund 保持相同锁序（先锁 payment_record 再改 payment_refund_record），避免 InnoDB AB-BA 死锁
        paymentRecordMapper.selectByIdForUpdate(paymentRecordId);
        int updatedRefund = refundRecordMapper.update(null, Wrappers.<PaymentRefundRecord>lambdaUpdate()
                .set(PaymentRefundRecord::getStatus, RefundStatus.SUCCESS)
                .set(PaymentRefundRecord::getChannelRefundNo, channelRefundNo)
                .set(PaymentRefundRecord::getLastError, null)
                .eq(PaymentRefundRecord::getRefundNo, refundNo)
                .eq(PaymentRefundRecord::getStatus, RefundStatus.PROCESSING));
        if (updatedRefund == 0) {
            return;
        }
        // MySQL UPDATE SET 从左到右求值，必须先按旧值判断状态，再累加 refund_amount（同时兼容标准 SQL）
        int updatedPay = paymentRecordMapper.update(null, Wrappers.<PaymentRecord>lambdaUpdate()
                .setSql("status = CASE WHEN refund_amount + {0} >= amount THEN "
                        + PaymentStatus.REFUNDED.getCode()
                        + " ELSE status END, refund_amount = refund_amount + {0}", amount)
                .set(PaymentRecord::getRefundTime, LocalDateTime.now())
                .eq(PaymentRecord::getId, paymentRecordId)
                .eq(PaymentRecord::getStatus, PaymentStatus.SUCCESS)
                .apply("refund_amount + {0} <= amount", amount));
        BizException.throwIf(updatedPay == 0, TradeErrorCode.PAY_REFUND_INVALID);
    }

    private void ensureRefundCapacity(PaymentRecord record, BigDecimal amount) {
        BigDecimal refunded = record.getRefundAmount() == null ? BigDecimal.ZERO : record.getRefundAmount();
        BigDecimal processing = refundRecordMapper.sumProcessingAmount(record.getId());
        if (processing == null) {
            processing = BigDecimal.ZERO;
        }
        BizException.throwIf(refunded.add(processing).add(amount).compareTo(record.getAmount()) > 0,
                TradeErrorCode.PAY_REFUND_INVALID);
    }

    private static BigDecimal remainingRefundable(PaymentRecord record) {
        BigDecimal refunded = record.getRefundAmount() == null ? BigDecimal.ZERO : record.getRefundAmount();
        return record.getAmount().subtract(refunded);
    }

    /**
     * 统一用数据库时钟 NOW(3) 判断并原子接管超时未完成的 PROCESSING 退款，
     * 避免应用与数据库时区/时钟偏差导致把刚创建的退款误判为超时并触发重复调用渠道。
     */
    private boolean claimStaleProcessing(Long id, Long operatorId) {
        int updated = refundRecordMapper.update(null, Wrappers.<PaymentRefundRecord>lambdaUpdate()
                .set(PaymentRefundRecord::getLastError, null)
                .set(operatorId != null, PaymentRefundRecord::getOperatorId, operatorId)
                .setSql("update_time = NOW(3)")
                .eq(PaymentRefundRecord::getId, id)
                .eq(PaymentRefundRecord::getStatus, RefundStatus.PROCESSING)
                .apply("update_time < DATE_SUB(NOW(3), INTERVAL " + STALE_REFUND_SECONDS + " SECOND)"));
        return updated > 0;
    }

    private void reopenFailedRefund(Long id, BigDecimal amount, Long operatorId) {
        int updated = refundRecordMapper.update(null, Wrappers.<PaymentRefundRecord>lambdaUpdate()
                .set(PaymentRefundRecord::getStatus, RefundStatus.PROCESSING)
                .set(PaymentRefundRecord::getAmount, amount)
                .set(PaymentRefundRecord::getLastError, null)
                .set(operatorId != null, PaymentRefundRecord::getOperatorId, operatorId)
                .setSql("update_time = NOW(3)")
                .eq(PaymentRefundRecord::getId, id)
                .eq(PaymentRefundRecord::getStatus, RefundStatus.FAILED));
        BizException.throwIf(updated == 0, TradeErrorCode.PAY_REFUND_IN_PROGRESS);
    }

    private void insertProcessingRefund(String refundNo, String orderSn, Long paymentRecordId,
                                        String bizType, String bizId, BigDecimal amount,
                                        String reason, Long operatorId) {
        PaymentRefundRecord row = new PaymentRefundRecord();
        row.setRefundNo(refundNo);
        row.setOrderSn(orderSn);
        row.setPaymentRecordId(paymentRecordId);
        row.setBizType(bizType);
        row.setBizId(bizId);
        row.setAmount(amount);
        row.setReason(reason);
        row.setStatus(RefundStatus.PROCESSING);
        row.setOperatorId(operatorId);
        try {
            refundRecordMapper.insert(row);
        } catch (DuplicateKeyException e) {
            throw new BizException(TradeErrorCode.PAY_REFUND_IN_PROGRESS);
        }
    }

    private void recordRefundFailure(String refundNo, RuntimeException cause) {
        String error = truncateError(cause.getMessage());
        boolean definiteFail = cause instanceof BizException biz && biz.getErrorCode() == TradeErrorCode.PAY_REFUND_FAILED;
        tradeMetrics.refundFailed(!definiteFail);
        try {
            transactionTemplate.executeWithoutResult(status -> {
                var update = Wrappers.<PaymentRefundRecord>lambdaUpdate()
                        .set(PaymentRefundRecord::getLastError, error)
                        .eq(PaymentRefundRecord::getRefundNo, refundNo)
                        .eq(PaymentRefundRecord::getStatus, RefundStatus.PROCESSING);
                if (definiteFail) {
                    update.set(PaymentRefundRecord::getStatus, RefundStatus.FAILED);
                }
                refundRecordMapper.update(null, update);
            });
        } catch (RuntimeException ex) {
            log.warn("回写退款失败状态异常，refundNo={}", refundNo, ex);
        }
    }

    private static String truncateError(String msg) {
        if (msg == null || msg.isBlank()) {
            return "渠道退款异常";
        }
        return msg.length() > 500 ? msg.substring(0, 500) : msg;
    }

    private static boolean isPaidTradeStatus(String tradeStatus) {
        return "TRADE_SUCCESS".equals(tradeStatus) || "TRADE_FINISHED".equals(tradeStatus);
    }

    private PaymentGateway gateway() {
        MockPaymentGateway mock = mockGateway.getIfAvailable();
        if (mock != null) {
            return mock;
        }
        AlipayGateway alipay = alipayGateway.getIfAvailable();
        if (alipay != null) {
            return alipay;
        }
        throw new BizException(TradeErrorCode.PAY_CHANNEL_DISABLED);
    }

    private PaymentRecord ensureRecord(TradeOrder order) {
        PaymentRecord existing = paymentRecordMapper.selectOne(Wrappers.<PaymentRecord>lambdaQuery()
                .eq(PaymentRecord::getOrderSn, order.getOrderSn())
                .eq(PaymentRecord::getPayType, PAY_TYPE_ALIPAY));
        if (existing != null) {
            return existing;
        }
        PaymentRecord record = new PaymentRecord();
        record.setOrderSn(order.getOrderSn());
        record.setPayType(PAY_TYPE_ALIPAY);
        record.setAmount(order.getPayAmount());
        record.setRefundAmount(BigDecimal.ZERO);
        record.setStatus(PaymentStatus.WAIT_PAY);
        try {
            paymentRecordMapper.insert(record);
            return record;
        } catch (DuplicateKeyException e) {
            return paymentRecordMapper.selectOne(Wrappers.<PaymentRecord>lambdaQuery()
                    .eq(PaymentRecord::getOrderSn, order.getOrderSn())
                    .eq(PaymentRecord::getPayType, PAY_TYPE_ALIPAY));
        }
    }

    private void markSuccess(PaymentRecord record, String channelTradeNo) {
        paymentRecordMapper.update(null, Wrappers.<PaymentRecord>lambdaUpdate()
                .set(PaymentRecord::getStatus, PaymentStatus.SUCCESS)
                .set(PaymentRecord::getChannelTradeNo, channelTradeNo)
                .set(PaymentRecord::getNotifyTime, LocalDateTime.now())
                .eq(PaymentRecord::getId, record.getId())
                .eq(PaymentRecord::getStatus, PaymentStatus.WAIT_PAY));
    }

    private void markRefundRequired(PaymentRecord record, String channelTradeNo) {
        int updated = paymentRecordMapper.update(null, Wrappers.<PaymentRecord>lambdaUpdate()
                .set(PaymentRecord::getStatus, PaymentStatus.REFUND_REQUIRED)
                .set(PaymentRecord::getChannelTradeNo, channelTradeNo)
                .set(PaymentRecord::getNotifyTime, LocalDateTime.now())
                .eq(PaymentRecord::getId, record.getId())
                .in(PaymentRecord::getStatus, PaymentStatus.WAIT_PAY, PaymentStatus.SUCCESS, PaymentStatus.CLOSED));
        if (updated == 1) {
            tradeMetrics.payAfterClose();
            log.error("订单已关闭但收到支付成功通知，需退款，orderSn={}，渠道交易号={}", record.getOrderSn(), channelTradeNo);
        }
    }

    private record PreparedRefund(boolean done, Long paymentRecordId, BigDecimal amount) {
        static PreparedRefund completed() {
            return new PreparedRefund(true, null, null);
        }

        static PreparedRefund proceed(Long paymentRecordId, BigDecimal amount) {
            return new PreparedRefund(false, paymentRecordId, amount);
        }
    }
}
