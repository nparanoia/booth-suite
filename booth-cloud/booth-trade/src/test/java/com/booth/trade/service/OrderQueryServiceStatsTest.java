package com.booth.trade.service;

import com.booth.trade.enums.OrderStatus;
import com.booth.trade.mapper.PaymentRecordMapper;
import com.booth.trade.mapper.TradeOrderMapper;
import com.booth.trade.vo.OrderStatsVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderQueryServiceStatsTest {

    @Mock
    private TradeOrderMapper orderMapper;

    @Mock
    private OrderLifecycleService lifecycleService;

    @Mock
    private PaymentRecordMapper paymentRecordMapper;

    private OrderQueryService service;

    @BeforeEach
    void setUp() {
        service = new OrderQueryService(orderMapper, lifecycleService, paymentRecordMapper);
    }

    @Test
    void aggregatesStatusCountsAndFillsMissingDays() {
        TradeOrderMapper.StatusCountRow waitPay = new TradeOrderMapper.StatusCountRow();
        waitPay.setStatus(OrderStatus.WAIT_PAY.getCode());
        waitPay.setCnt(2L);
        TradeOrderMapper.StatusCountRow delivered = new TradeOrderMapper.StatusCountRow();
        delivered.setStatus(OrderStatus.DELIVERED.getCode());
        delivered.setCnt(5L);
        when(orderMapper.countByStatus()).thenReturn(List.of(waitPay, delivered));

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        TradeOrderMapper.DailyPaidRow todayRow = new TradeOrderMapper.DailyPaidRow();
        todayRow.setDay(today.toString());
        todayRow.setOrderCount(3L);
        todayRow.setPaidAmount(new BigDecimal("299.50"));
        when(orderMapper.dailyPaidStats(any())).thenReturn(List.of(todayRow));

        OrderStatsVO stats = service.adminStats(7);

        assertThat(stats.totalCount()).isEqualTo(7L);
        assertThat(stats.statusCounts())
                .containsEntry("WAIT_PAY", 2L)
                .containsEntry("WAIT_DELIVER", 0L)
                .containsEntry("DELIVERED", 5L)
                .containsEntry("COMPLETED", 0L)
                .containsEntry("CLOSED", 0L);
        assertThat(stats.paidAmount()).isEqualByComparingTo("299.50");
        assertThat(stats.daily()).hasSize(7);
        assertThat(stats.daily().get(0).date()).isEqualTo(today.minusDays(6).toString());
        assertThat(stats.daily().get(0).paidAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(stats.daily().get(6).date()).isEqualTo(today.toString());
        assertThat(stats.daily().get(6).orderCount()).isEqualTo(3L);
    }

    @Test
    void clampsDaysRangeBetweenOneAndThirty() {
        when(orderMapper.countByStatus()).thenReturn(List.of());
        when(orderMapper.dailyPaidStats(any())).thenReturn(List.of());

        assertThat(service.adminStats(0).daily()).hasSize(1);
        assertThat(service.adminStats(99).daily()).hasSize(30);
    }
}
