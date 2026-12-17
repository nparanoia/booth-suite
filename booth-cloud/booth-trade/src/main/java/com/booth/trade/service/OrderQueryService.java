package com.booth.trade.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.booth.common.core.result.PageResult;
import com.booth.common.mybatis.page.PageResults;
import com.booth.trade.dto.OrderQuery;
import com.booth.trade.entity.PaymentRecord;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.entity.TradeOrderItem;
import com.booth.trade.enums.OrderStatus;
import com.booth.trade.mapper.PaymentRecordMapper;
import com.booth.trade.mapper.TradeOrderMapper;
import com.booth.trade.vo.OrderDetailVO;
import com.booth.trade.vo.OrderItemVO;
import com.booth.trade.vo.OrderStatsVO;
import com.booth.trade.vo.OrderSummaryVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class OrderQueryService {

    private final TradeOrderMapper orderMapper;
    private final OrderLifecycleService lifecycleService;
    private final PaymentRecordMapper paymentRecordMapper;

    public PageResult<OrderSummaryVO> pageMine(Long memberId, OrderQuery query) {
        Page<TradeOrder> page = orderMapper.selectPage(query.toPage(), Wrappers.<TradeOrder>lambdaQuery()
                .eq(TradeOrder::getMemberId, memberId)
                .eq(TradeOrder::getMemberDeleted, false)
                .eq(query.getStatus() != null, TradeOrder::getStatus, query.getStatus())
                .eq(StringUtils.hasText(query.getOrderSn()), TradeOrder::getOrderSn, query.getOrderSn())
                .orderByDesc(TradeOrder::getId));
        return PageResults.of(page, this::toSummary);
    }

    public OrderDetailVO detailMine(Long memberId, String orderSn) {
        return toDetail(lifecycleService.requireMember(memberId, orderSn));
    }

    public PageResult<OrderSummaryVO> pageAdmin(OrderQuery query) {
        Page<TradeOrder> page = orderMapper.selectPage(query.toPage(), Wrappers.<TradeOrder>lambdaQuery()
                .eq(query.getStatus() != null, TradeOrder::getStatus, query.getStatus())
                .eq(StringUtils.hasText(query.getOrderSn()), TradeOrder::getOrderSn, query.getOrderSn())
                .orderByDesc(TradeOrder::getId));
        return PageResults.of(page, this::toSummary);
    }

    public OrderDetailVO detailAdmin(String orderSn) {
        return toDetail(lifecycleService.require(orderSn));
    }

    public OrderStatsVO adminStats(int days) {
        int clampedDays = Math.max(1, Math.min(days, 30));
        Map<String, Long> statusCounts = new LinkedHashMap<>();
        Map<Integer, String> codeToName = new HashMap<>();
        for (OrderStatus status : OrderStatus.values()) {
            statusCounts.put(status.name(), 0L);
            codeToName.put(status.getCode(), status.name());
        }
        long totalCount = 0L;
        List<TradeOrderMapper.StatusCountRow> rows = orderMapper.countByStatus();
        if (rows != null) {
            for (TradeOrderMapper.StatusCountRow row : rows) {
                if (row == null || row.getStatus() == null) {
                    continue;
                }
                long cnt = row.getCnt() == null ? 0L : row.getCnt();
                totalCount += cnt;
                String name = codeToName.get(row.getStatus());
                if (name != null) {
                    statusCounts.put(name, cnt);
                }
            }
        }

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        LocalDate start = today.minusDays(clampedDays - 1L);
        LocalDateTime since = start.atStartOfDay();

        Map<String, TradeOrderMapper.DailyPaidRow> dailyMap = new HashMap<>();
        List<TradeOrderMapper.DailyPaidRow> dailyRows = orderMapper.dailyPaidStats(since);
        if (dailyRows != null) {
            for (TradeOrderMapper.DailyPaidRow row : dailyRows) {
                if (row != null && row.getDay() != null) {
                    dailyMap.put(row.getDay(), row);
                }
            }
        }

        List<OrderStatsVO.DailyStat> daily = new ArrayList<>(clampedDays);
        BigDecimal totalPaid = BigDecimal.ZERO;
        for (int i = 0; i < clampedDays; i++) {
            String dateStr = start.plusDays(i).toString();
            TradeOrderMapper.DailyPaidRow row = dailyMap.get(dateStr);
            long count = row != null && row.getOrderCount() != null ? row.getOrderCount() : 0L;
            BigDecimal amount = row != null && row.getPaidAmount() != null ? row.getPaidAmount() : BigDecimal.ZERO;
            totalPaid = totalPaid.add(amount);
            daily.add(new OrderStatsVO.DailyStat(dateStr, count, amount));
        }

        return new OrderStatsVO(totalCount, statusCounts, totalPaid, daily);
    }

    private OrderSummaryVO toSummary(TradeOrder order) {
        return new OrderSummaryVO(order.getOrderSn(), order.getStatus(), order.getPayAmount(), order.getCreateTime());
    }

    private OrderDetailVO toDetail(TradeOrder order) {
        List<OrderItemVO> items = lifecycleService.items(order.getId()).stream().map(this::toItem).toList();
        PaymentRecord payment = paymentRecordMapper.selectOne(Wrappers.<PaymentRecord>lambdaQuery()
                .eq(PaymentRecord::getOrderSn, order.getOrderSn())
                .orderByDesc(PaymentRecord::getId)
                .last("LIMIT 1"));
        return new OrderDetailVO(order.getOrderSn(), order.getMemberId(), order.getMemberUsername(), order.getStatus(),
                order.getOrderType(),
                order.getTotalAmount(), order.getFreightAmount(), order.getCouponAmount(), order.getIntegrationAmount(),
                order.getPayAmount(), order.getUseIntegration(), order.getRewardIntegration(), order.getPayType(),
                payment == null ? null : payment.getStatus(), order.getPaymentTime(),
                order.getReceiverName(), order.getReceiverPhone(), order.getReceiverProvince(), order.getReceiverCity(),
                order.getReceiverRegion(), order.getReceiverDetailAddress(), order.getNote(),
                order.getDeliveryCompany(), order.getDeliverySn(), order.getDeliveryTime(), order.getReceiveTime(),
                order.getCloseTime(), order.getCloseReason(), order.getCreateTime(), items);
    }

    private OrderItemVO toItem(TradeOrderItem item) {
        return new OrderItemVO(item.getSkuId(), item.getProductName(), item.getProductPic(), item.getSpecData(),
                item.getPrice(), item.getQuantity(), item.getRealAmount(), item.getId());
    }
}
