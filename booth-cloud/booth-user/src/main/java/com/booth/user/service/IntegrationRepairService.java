package com.booth.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.booth.api.trade.OrderInnerClient;
import com.booth.api.trade.dto.OrderStatusDTO;
import com.booth.user.entity.MemberIntegrationLog;
import com.booth.user.mapper.MemberIntegrationLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 扣减已经记账、退回却没写上的流水。订单不存在或已关闭时补退。
 * 使用 reconciled 标记与 id 游标分页，避免历史已支付或待支付订单饿死后续异常流水。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IntegrationRepairService {

    private static final int PAID_MIN = 1;
    private static final int PAID_MAX = 3;
    private static final int CLOSED = 4;
    private static final int BATCH_SIZE = 50;
    private static final int MAX_BATCHES = 20;

    private final MemberIntegrationLogMapper logMapper;
    private final IntegrationService integrationService;
    private final OrderInnerClient orderInnerClient;

    public void refundClosedOrMissing() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(2);
        long lastId = 0L;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            List<MemberIntegrationLog> deducts = logMapper.selectList(Wrappers.<MemberIntegrationLog>lambdaQuery()
                    .eq(MemberIntegrationLog::getBizType, IntegrationService.ORDER_DEDUCT)
                    .eq(MemberIntegrationLog::getReconciled, false)
                    .gt(MemberIntegrationLog::getId, lastId)
                    .lt(MemberIntegrationLog::getCreateTime, cutoff)
                    .orderByAsc(MemberIntegrationLog::getId)
                    .last("LIMIT " + BATCH_SIZE));
            if (deducts.isEmpty()) {
                break;
            }
            for (MemberIntegrationLog deduct : deducts) {
                lastId = deduct.getId();
                try {
                    OrderStatusDTO status = orderInnerClient.status(deduct.getBizNo()).dataOrThrow();
                    if (status.exists() && status.status() != null
                            && status.status() >= PAID_MIN && status.status() <= PAID_MAX) {
                        markReconciled(deduct.getId());
                        continue;
                    }
                    if (status.exists() && (status.status() == null || status.status() != CLOSED)) {
                        continue;
                    }
                    integrationService.refund(deduct.getMemberId(), deduct.getBizNo(), -deduct.getChangeAmount());
                    markReconciled(deduct.getId());
                    log.info("对账退回积分，bizNo={}", deduct.getBizNo());
                } catch (RuntimeException e) {
                    log.warn("对账退回积分失败，bizNo={}", deduct.getBizNo(), e);
                }
            }
            if (deducts.size() < BATCH_SIZE) {
                break;
            }
        }
    }

    private void markReconciled(Long id) {
        logMapper.update(null, Wrappers.<MemberIntegrationLog>lambdaUpdate()
                .set(MemberIntegrationLog::getReconciled, true)
                .eq(MemberIntegrationLog::getId, id)
                .eq(MemberIntegrationLog::getReconciled, false));
    }
}
