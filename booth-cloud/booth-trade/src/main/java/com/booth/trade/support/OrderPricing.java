package com.booth.trade.support;

import com.booth.common.core.exception.BizException;
import com.booth.trade.error.TradeErrorCode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 金额全部用 BigDecimal，保留 2 位、四舍五入。
 * 100 积分抵 1 元，抵扣不超过商品总额的 50%，且应付金额不能小于 0.01。
 * 优惠按明细金额比例分摊，最后一行吃掉尾差；定向优惠券只在适用 SKU 范围内分摊。
 */
public final class OrderPricing {

    public static final int POINTS_PER_YUAN = 100;
    public static final BigDecimal MAX_DEDUCT_RATIO = new BigDecimal("0.50");
    public static final BigDecimal MIN_PAY = new BigDecimal("0.01");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private OrderPricing() {
    }

    public record Line(long skuId, BigDecimal unitPrice, int quantity) {
        public BigDecimal amount() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity));
        }
    }

    public record Share(long skuId, BigDecimal couponAmount, BigDecimal integrationAmount, BigDecimal realAmount) {
    }

    public record Priced(
            BigDecimal goodsAmount,
            BigDecimal couponAmount,
            BigDecimal integrationAmount,
            int useIntegration,
            int maxUseIntegration,
            BigDecimal payAmount,
            List<Share> shares) {
    }

    public static Priced price(List<Line> lines, BigDecimal couponAmount, int requestedPoints, int memberPoints) {
        return price(lines, couponAmount, null, requestedPoints, memberPoints);
    }

    public static Priced price(List<Line> lines, BigDecimal couponAmount, Set<Long> eligibleSkuIds,
                               int requestedPoints, int memberPoints) {
        BigDecimal goods = lines.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BizException.throwIf(goods.signum() <= 0, TradeErrorCode.ORDER_ITEM_EMPTY);
        BigDecimal coupon = couponAmount == null ? BigDecimal.ZERO : couponAmount.setScale(2, RoundingMode.HALF_UP);
        BigDecimal room = goods.subtract(MIN_PAY);
        BizException.throwIf(coupon.compareTo(BigDecimal.ZERO) < 0 || coupon.compareTo(room) > 0,
                TradeErrorCode.ORDER_PAY_TOO_SMALL);
        if (eligibleSkuIds != null && coupon.signum() > 0) {
            BigDecimal eligibleGoods = lines.stream()
                    .filter(line -> eligibleSkuIds.contains(line.skuId()))
                    .map(Line::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BizException.throwIf(coupon.compareTo(eligibleGoods) > 0, TradeErrorCode.COUPON_NOT_APPLICABLE);
        }

        int maxByRatio = goods.multiply(MAX_DEDUCT_RATIO).multiply(HUNDRED).setScale(0, RoundingMode.DOWN).intValue();
        int maxByRoom = room.subtract(coupon).multiply(HUNDRED).setScale(0, RoundingMode.DOWN).intValue();
        int maxUse = Math.max(0, Math.min(Math.max(memberPoints, 0), Math.min(maxByRatio, maxByRoom)));
        int use = Math.min(Math.max(requestedPoints, 0), maxUse);
        BigDecimal integrationAmount = BigDecimal.valueOf(use).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        BigDecimal pay = goods.subtract(coupon).subtract(integrationAmount);
        return new Priced(goods, coupon, integrationAmount, use, maxUse, pay,
                apportion(lines, goods, coupon, eligibleSkuIds, integrationAmount));
    }

    /**
     * 先按比例分，最后一行吃尾差。某一行因此变成负数时，把多出来的优惠挪到还有剩余货款的行上。
     * 定向优惠券仅能在适用行之间挪动，积分可在全单行之间挪动。
     */
    private static List<Share> apportion(List<Line> lines, BigDecimal goods, BigDecimal coupon,
                                         Set<Long> eligibleSkuIds, BigDecimal points) {
        int size = lines.size();
        BigDecimal[] couponShares = apportionCoupon(lines, goods, coupon, eligibleSkuIds);
        BigDecimal[] pointShares = new BigDecimal[size];
        BigDecimal pointLeft = points;
        for (int i = 0; i < size; i++) {
            boolean last = i == size - 1;
            BigDecimal amount = lines.get(i).amount();
            pointShares[i] = last ? pointLeft : points.multiply(amount).divide(goods, 2, RoundingMode.HALF_UP);
            if (!last) {
                pointLeft = pointLeft.subtract(pointShares[i]);
            }
        }
        moveCouponOverflow(lines, couponShares, eligibleSkuIds);
        movePointOverflow(lines, couponShares, pointShares);
        List<Share> shares = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            Line line = lines.get(i);
            shares.add(new Share(line.skuId(), couponShares[i], pointShares[i],
                    line.amount().subtract(couponShares[i]).subtract(pointShares[i])));
        }
        return shares;
    }

    private static BigDecimal[] apportionCoupon(List<Line> lines, BigDecimal goods, BigDecimal coupon,
                                                Set<Long> eligibleSkuIds) {
        int size = lines.size();
        BigDecimal[] couponShares = new BigDecimal[size];
        if (coupon.signum() == 0) {
            for (int i = 0; i < size; i++) {
                couponShares[i] = BigDecimal.ZERO;
            }
            return couponShares;
        }
        if (eligibleSkuIds == null) {
            BigDecimal left = coupon;
            for (int i = 0; i < size; i++) {
                boolean last = i == size - 1;
                couponShares[i] = last ? left
                        : coupon.multiply(lines.get(i).amount()).divide(goods, 2, RoundingMode.HALF_UP);
                if (!last) {
                    left = left.subtract(couponShares[i]);
                }
            }
            return couponShares;
        }
        int lastEligibleIdx = -1;
        BigDecimal eligibleGoods = BigDecimal.ZERO;
        for (int i = 0; i < size; i++) {
            if (eligibleSkuIds.contains(lines.get(i).skuId())) {
                lastEligibleIdx = i;
                eligibleGoods = eligibleGoods.add(lines.get(i).amount());
            }
        }
        BigDecimal left = coupon;
        for (int i = 0; i < size; i++) {
            if (!eligibleSkuIds.contains(lines.get(i).skuId())) {
                couponShares[i] = BigDecimal.ZERO;
                continue;
            }
            if (i == lastEligibleIdx) {
                couponShares[i] = left;
            } else {
                couponShares[i] = coupon.multiply(lines.get(i).amount()).divide(eligibleGoods, 2, RoundingMode.HALF_UP);
                left = left.subtract(couponShares[i]);
            }
        }
        return couponShares;
    }

    private static void moveCouponOverflow(List<Line> lines, BigDecimal[] coupons, Set<Long> eligibleSkuIds) {
        for (int i = 0; i < lines.size(); i++) {
            BigDecimal overflow = coupons[i].subtract(lines.get(i).amount());
            for (int j = 0; j < lines.size() && overflow.signum() > 0; j++) {
                if (j == i || (eligibleSkuIds != null && !eligibleSkuIds.contains(lines.get(j).skuId()))) {
                    continue;
                }
                BigDecimal room = lines.get(j).amount().subtract(coupons[j]);
                if (room.signum() <= 0) {
                    continue;
                }
                BigDecimal move = coupons[i].min(room).min(overflow);
                if (move.signum() > 0) {
                    coupons[i] = coupons[i].subtract(move);
                    coupons[j] = coupons[j].add(move);
                    overflow = overflow.subtract(move);
                }
            }
            BizException.throwIf(overflow.signum() > 0, TradeErrorCode.ORDER_PAY_TOO_SMALL, "优惠券分摊后出现负的明细金额");
        }
    }

    private static void movePointOverflow(List<Line> lines, BigDecimal[] coupons, BigDecimal[] points) {
        for (int i = 0; i < lines.size(); i++) {
            BigDecimal overflow = coupons[i].add(points[i]).subtract(lines.get(i).amount());
            for (int j = 0; j < lines.size() && overflow.signum() > 0; j++) {
                if (j == i) {
                    continue;
                }
                BigDecimal room = lines.get(j).amount().subtract(coupons[j]).subtract(points[j]);
                if (room.signum() <= 0) {
                    continue;
                }
                BigDecimal move = points[i].min(room).min(overflow);
                if (move.signum() > 0) {
                    points[i] = points[i].subtract(move);
                    points[j] = points[j].add(move);
                    overflow = overflow.subtract(move);
                }
            }
            BizException.throwIf(overflow.signum() > 0, TradeErrorCode.ORDER_PAY_TOO_SMALL, "优惠分摊后出现负的明细金额");
        }
    }
}
