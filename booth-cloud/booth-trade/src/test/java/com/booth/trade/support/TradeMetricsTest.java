package com.booth.trade.support;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TradeMetricsTest {

    @Test
    void recordsOrderAndSeckillDurationsOutcomesAndRefundFailures() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TradeMetrics metrics = new TradeMetrics(registry);

        metrics.seckillReserveOutcome("accepted");
        metrics.seckillReserveOutcome("sold_out");
        metrics.seckillReserveOutcome("repeat");
        metrics.seckillReserveOutcome("not_started");
        metrics.recordSeckillReserveDuration(TimeUnit.MILLISECONDS.toNanos(12));
        metrics.recordOrderCreateDuration(TimeUnit.MILLISECONDS.toNanos(35));
        metrics.refundFailed(true);
        metrics.refundFailed(false);

        assertEquals(1.0, registry.counter("booth.seckill.reserve", "outcome", "accepted").count());
        assertEquals(1.0, registry.counter("booth.seckill.reserve", "outcome", "sold_out").count());
        assertEquals(1.0, registry.counter("booth.seckill.reserve", "outcome", "repeat").count());
        assertEquals(1.0, registry.counter("booth.seckill.reserve", "outcome", "not_started").count());
        assertEquals(1.0, registry.timer("booth.seckill.reserve.duration").count());
        assertEquals(1.0, registry.timer("booth.order.create.duration").count());
        assertTrue(registry.timer("booth.order.create.duration").totalTime(TimeUnit.MILLISECONDS) >= 35.0);
        assertEquals(1.0, registry.counter("booth.pay.refund.failed", "outcome", "uncertain").count());
        assertEquals(1.0, registry.counter("booth.pay.refund.failed", "outcome", "definite").count());
    }
}
