package com.booth.trade.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.booth.api.product.SkuInnerClient;
import com.booth.api.product.StockInnerClient;
import com.booth.api.user.IntegrationInnerClient;
import com.booth.api.user.MemberInnerClient;
import com.booth.common.core.exception.BizException;
import com.booth.trade.entity.PaymentRecord;
import com.booth.trade.entity.PaymentRefundRecord;
import com.booth.trade.entity.TradeOrder;
import com.booth.trade.enums.OrderStatus;
import com.booth.trade.enums.PaymentStatus;
import com.booth.trade.enums.RefundStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.PaymentRecordMapper;
import com.booth.trade.mapper.PaymentRefundRecordMapper;
import com.booth.trade.mapper.TradeOrderMapper;
import com.booth.trade.pay.MockPaymentGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 真实 MySQL 8.4 + Flyway V1~V7 下，三段式独立退款流水并发幂等与关单晚到付款集成测试。
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.nacos.discovery.register-enabled=false",
        "spring.task.scheduling.enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "booth.pay.mock-enabled=true",
        "booth.pay.allow-dev-secret=true",
        "booth.security.allow-dev-secret=true"
})
class PaymentRefundConcurrencyIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("booth_trade")
            .withUsername("booth")
            .withPassword("booth123")
            .withStartupTimeoutSeconds(240)
            .withConnectTimeoutSeconds(240);

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl() + "?characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @MockitoBean
    private MockPaymentGateway mockPaymentGateway;
    @MockitoBean
    private StringRedisTemplate redis;
    @MockitoBean
    private RabbitTemplate rabbitTemplate;
    @MockitoBean
    private SkuInnerClient skuInnerClient;
    @MockitoBean
    private StockInnerClient stockInnerClient;
    @MockitoBean
    private MemberInnerClient memberInnerClient;
    @MockitoBean
    private IntegrationInnerClient integrationInnerClient;

    @Autowired
    private PaymentService paymentService;
    @Autowired
    private TradeOrderMapper orderMapper;
    @Autowired
    private PaymentRecordMapper paymentRecordMapper;
    @Autowired
    private PaymentRefundRecordMapper refundRecordMapper;

    @BeforeEach
    void cleanDb() {
        refundRecordMapper.delete(Wrappers.<PaymentRefundRecord>query().ge("id", 0));
        paymentRecordMapper.delete(Wrappers.<PaymentRecord>query().ge("id", 0));
        orderMapper.delete(Wrappers.<TradeOrder>query().ge("id", 0));
    }

    @Test
    void concurrentRefundAfterCloseCallsGatewayOnceAndTransitionsToRefunded() throws Exception {
        String orderSn = "PAY-IT-CLOSE-1";
        insertOrder(orderSn, OrderStatus.CLOSED, new BigDecimal("88.00"));
        PaymentRecord pay = new PaymentRecord();
        pay.setOrderSn(orderSn);
        pay.setPayType(1);
        pay.setAmount(new BigDecimal("88.00"));
        pay.setChannelTradeNo("ALI-IT-1");
        pay.setStatus(PaymentStatus.REFUND_REQUIRED);
        paymentRecordMapper.insert(pay);

        AtomicInteger gatewayCalls = new AtomicInteger();
        when(mockPaymentGateway.refund(anyString(), anyString(), any(BigDecimal.class), anyString()))
                .thenAnswer(inv -> {
                    gatewayCalls.incrementAndGet();
                    Thread.sleep(150L);
                    return "CH-REF-" + inv.getArgument(1);
                });

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger inProgress = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        paymentService.refundAfterClose(orderSn, 100L);
                        succeeded.incrementAndGet();
                    } catch (BizException ex) {
                        if (ex.getErrorCode() == TradeErrorCode.PAY_REFUND_IN_PROGRESS) {
                            inProgress.incrementAndGet();
                        } else {
                            throw ex;
                        }
                    }
                    return null;
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, gatewayCalls.get());
        assertEquals(threads, succeeded.get() + inProgress.get());
        PaymentRecord afterPay = paymentRecordMapper.selectByOrderSnAndPayTypeForUpdate(orderSn, 1);
        assertEquals(PaymentStatus.REFUNDED, afterPay.getStatus());
        assertEquals(0, new BigDecimal("88.00").compareTo(afterPay.getRefundAmount()));
        PaymentRefundRecord refundRow = refundRecordMapper.selectByRefundNoForUpdate("CLOSE-" + orderSn);
        assertEquals(RefundStatus.SUCCESS, refundRow.getStatus());
    }

    @Test
    void latePaymentAfterOrderCloseMarksRefundRequiredWithoutRevivingOrder() {
        String orderSn = "PAY-IT-LATE-1";
        insertOrder(orderSn, OrderStatus.CLOSED, new BigDecimal("50.00"));
        PaymentRecord waitPay = new PaymentRecord();
        waitPay.setOrderSn(orderSn);
        waitPay.setPayType(1);
        waitPay.setAmount(new BigDecimal("50.00"));
        waitPay.setStatus(PaymentStatus.CLOSED);
        paymentRecordMapper.insert(waitPay);

        String res = paymentService.handleSuccess(orderSn, new BigDecimal("50.00"), "TRADE_SUCCESS", "ALI-LATE-1", 1);
        assertEquals("success", res);
        TradeOrder orderAfter = orderMapper.selectOne(Wrappers.<TradeOrder>lambdaQuery().eq(TradeOrder::getOrderSn, orderSn));
        assertEquals(OrderStatus.CLOSED, orderAfter.getStatus());
        PaymentRecord payAfter = paymentRecordMapper.selectOne(Wrappers.<PaymentRecord>lambdaQuery().eq(PaymentRecord::getOrderSn, orderSn));
        assertEquals(PaymentStatus.REFUND_REQUIRED, payAfter.getStatus());
    }

    private void insertOrder(String orderSn, OrderStatus status, BigDecimal amount) {
        TradeOrder order = new TradeOrder();
        order.setOrderSn(orderSn);
        order.setMemberId(10L);
        order.setMemberUsername("alice");
        order.setOrderType(0);
        order.setStatus(status);
        order.setTotalAmount(amount);
        order.setFreightAmount(BigDecimal.ZERO);
        order.setCouponAmount(BigDecimal.ZERO);
        order.setIntegrationAmount(BigDecimal.ZERO);
        order.setPayAmount(amount);
        order.setUseIntegration(0);
        order.setRewardIntegration(0);
        order.setReceiverName("张三");
        order.setReceiverPhone("13800138000");
        order.setReceiverProvince("上海");
        order.setReceiverCity("上海市");
        order.setReceiverRegion("浦东新区");
        order.setReceiverDetailAddress("测试路1号");
        order.setMemberDeleted(false);
        orderMapper.insert(order);
    }
}
