package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.trade.entity.Coupon;
import com.booth.trade.entity.CouponScope;
import com.booth.trade.entity.MemberCoupon;
import com.booth.trade.enums.ReleaseStatus;
import com.booth.trade.mapper.CouponMapper;
import com.booth.trade.mapper.CouponScopeMapper;
import com.booth.trade.mapper.MemberCouponMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CouponServiceTest {

    private CouponScopeMapper scopeMapper;
    private CouponService service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), Coupon.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), CouponScope.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), MemberCoupon.class);

        scopeMapper = mock(CouponScopeMapper.class);
        service = new CouponService(mock(CouponMapper.class), scopeMapper, mock(MemberCouponMapper.class));
    }

    @Test
    void targetedCategoryCouponChecksEligibleSubtotalAgainstMinPointAndAmount() {
        Coupon coupon = new Coupon();
        coupon.setId(50L);
        coupon.setUseType(1);
        coupon.setMinPoint(new BigDecimal("100.00"));
        coupon.setAmount(new BigDecimal("10.00"));
        coupon.setStatus(ReleaseStatus.RELEASED);
        coupon.setUseStartTime(LocalDateTime.now().minusDays(1));
        coupon.setUseEndTime(LocalDateTime.now().plusDays(1));

        CouponScope scope = new CouponScope();
        scope.setCouponId(50L);
        scope.setScopeType(1);
        scope.setTargetId(10L);
        when(scopeMapper.selectList(any())).thenReturn(List.of(scope));

        // 1元指定分类 + 99元非指定分类：总额100元但指定分类仅1元，不得通过满100门槛
        List<CouponService.CouponOrderItem> mixedUnderThreshold = List.of(
                new CouponService.CouponOrderItem(1001L, 1L, 10L, new BigDecimal("1.00")),
                new CouponService.CouponOrderItem(1002L, 2L, 20L, new BigDecimal("99.00"))
        );
        assertFalse(service.applicable(coupon, mixedUnderThreshold, true));

        // 5元指定分类 + 95元非指定分类，面额10元 > 指定商品总额5元，不得适用
        coupon.setMinPoint(BigDecimal.ZERO);
        List<CouponService.CouponOrderItem> eligibleBelowCouponAmount = List.of(
                new CouponService.CouponOrderItem(1001L, 1L, 10L, new BigDecimal("5.00")),
                new CouponService.CouponOrderItem(1002L, 2L, 20L, new BigDecimal("95.00"))
        );
        assertFalse(service.applicable(coupon, eligibleBelowCouponAmount, true));

        // 100元指定分类 + 50元非指定分类，满足满100减10且仅命中 sku 1001
        coupon.setMinPoint(new BigDecimal("100.00"));
        List<CouponService.CouponOrderItem> eligibleOrder = List.of(
                new CouponService.CouponOrderItem(1001L, 1L, 10L, new BigDecimal("100.00")),
                new CouponService.CouponOrderItem(1002L, 2L, 20L, new BigDecimal("50.00"))
        );
        assertTrue(service.applicable(coupon, eligibleOrder, true));
        assertEquals(Set.of(1001L), service.eligibleSkuIds(coupon, eligibleOrder));
    }
}
