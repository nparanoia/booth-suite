package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.api.user.IntegrationInnerClient;
import com.booth.trade.entity.MemberCoupon;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.enums.MemberCouponStatus;
import com.booth.trade.enums.OrderStatus;
import com.booth.trade.mapper.MemberCouponMapper;
import com.booth.trade.mapper.TradeOrderMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderRepairServiceTest {

    private MemberCouponMapper memberCouponMapper;
    private CouponService couponService;
    private OrderLifecycleService orderLifecycleService;
    private OrderRepairService service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), MemberCoupon.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), TradeOrder.class);

        memberCouponMapper = mock(MemberCouponMapper.class);
        couponService = mock(CouponService.class);
        orderLifecycleService = mock(OrderLifecycleService.class);
        service = new OrderRepairService(
                memberCouponMapper,
                mock(TradeOrderMapper.class),
                couponService,
                orderLifecycleService,
                mock(IntegrationInnerClient.class));
    }

    @Test
    void repairCouponsAppliesLockTimeGraceAndCursorPaginatesPastWaitPayBatch() {
        List<MemberCoupon> batch1 = new ArrayList<>();
        for (long i = 1; i <= 100; i++) {
            batch1.add(locked(i, "ORD-WAIT-" + i));
            TradeOrder wait = new TradeOrder();
            wait.setOrderSn("ORD-WAIT-" + i);
            wait.setStatus(OrderStatus.WAIT_PAY);
            when(orderLifecycleService.find("ORD-WAIT-" + i)).thenReturn(wait);
        }

        MemberCoupon closedCoupon = locked(101L, "ORD-CLOSED-101");
        TradeOrder closedOrder = new TradeOrder();
        closedOrder.setOrderSn("ORD-CLOSED-101");
        closedOrder.setStatus(OrderStatus.CLOSED);
        when(orderLifecycleService.find("ORD-CLOSED-101")).thenReturn(closedOrder);

        MemberCoupon paidCoupon = locked(102L, "ORD-PAID-102");
        TradeOrder paidOrder = new TradeOrder();
        paidOrder.setOrderSn("ORD-PAID-102");
        paidOrder.setStatus(OrderStatus.WAIT_DELIVER);
        when(orderLifecycleService.find("ORD-PAID-102")).thenReturn(paidOrder);

        when(memberCouponMapper.selectList(any())).thenReturn(batch1, List.of(closedCoupon, paidCoupon));

        service.repairCoupons();

        ArgumentCaptor<LambdaQueryWrapper<MemberCoupon>> queryCaptor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(memberCouponMapper, times(2)).selectList(queryCaptor.capture());
        String firstWhere = queryCaptor.getAllValues().get(0).getSqlSegment();
        assertTrue(firstWhere.contains("lock_time"), "必须过滤 lock_time 宽限期，sql=" + firstWhere);

        verify(couponService).unlock("ORD-CLOSED-101");
        verify(couponService).markUsed("ORD-PAID-102");
    }

    private static MemberCoupon locked(long id, String orderSn) {
        MemberCoupon mc = new MemberCoupon();
        mc.setId(id);
        mc.setOrderSn(orderSn);
        mc.setStatus(MemberCouponStatus.LOCKED);
        mc.setLockTime(LocalDateTime.now().minusMinutes(5));
        return mc;
    }
}
