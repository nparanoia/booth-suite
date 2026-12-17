package com.booth.product.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.booth.api.product.dto.SkuSpec;
import com.booth.api.product.dto.StockItemDTO;
import com.booth.api.product.dto.StockLockRequest;
import com.booth.api.product.dto.StockReleaseRequest;
import com.booth.common.core.exception.BizException;
import com.booth.product.entity.Product;
import com.booth.product.entity.Sku;
import com.booth.product.entity.StockLockRecord;
import com.booth.product.enums.PublishStatus;
import com.booth.product.enums.StockLockStatus;
import com.booth.product.error.ProductErrorCode;
import com.booth.product.mapper.ProductMapper;
import com.booth.product.mapper.SkuMapper;
import com.booth.product.mapper.StockLockRecordMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 真实 MySQL 8.4 + Flyway 全量表结构下的并发锁库存、幂等扣减、释放防悬挂集成测试。
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.nacos.discovery.register-enabled=false",
        "spring.task.scheduling.enabled=false",
        "booth.security.allow-dev-secret=true"
})
class StockConcurrencyIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("booth_product")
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
    private ProductViewCache productViewCache;
    @MockitoBean
    private RedisMessageListenerContainer productCacheListener;

    @Autowired
    private StockInnerService stockInnerService;

    @Autowired
    private ProductMapper productMapper;

    @Autowired
    private SkuMapper skuMapper;

    @Autowired
    private StockLockRecordMapper lockRecordMapper;

    private Long skuId;

    @BeforeEach
    void seedSku() {
        lockRecordMapper.delete(Wrappers.<StockLockRecord>query().ge("id", 0));
        skuMapper.delete(Wrappers.<Sku>query().ge("id", 0));
        productMapper.delete(Wrappers.<Product>query().ge("id", 0));

        Product product = new Product();
        product.setCategoryId(1L);
        product.setBrandId(1L);
        product.setProductSn("SN-IT-" + System.nanoTime());
        product.setName("并发测试商品");
        product.setPrice(new BigDecimal("99.00"));
        product.setSale(0);
        product.setSort(0);
        product.setPublishStatus(PublishStatus.ON_SHELF);
        product.setNewStatus(false);
        product.setRecommendStatus(false);
        product.setGiftIntegration(0);
        product.setBrandName("Booth");
        product.setCategoryName("测试分类");
        product.setDeleted(0);
        productMapper.insert(product);

        Sku sku = new Sku();
        sku.setProductId(product.getId());
        sku.setSkuCode("SKU-IT-" + System.nanoTime());
        sku.setSpecData(List.of(new SkuSpec("规格", "默认")));
        sku.setPrice(new BigDecimal("99.00"));
        sku.setStock(10);
        sku.setLockStock(0);
        sku.setLowStock(2);
        sku.setSale(0);
        skuMapper.insert(sku);
        skuId = sku.getId();
    }

    @Test
    void concurrentLocksNeverOversellAndIdempotentLockDeductReleaseWork() throws Exception {
        int threads = 32;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        List<String> lockedOrders = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final String orderSn = "IT-ORD-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        stockInnerService.lock(new StockLockRequest(orderSn, List.of(new StockItemDTO(skuId, 1))));
                        lockedOrders.add(orderSn);
                        succeeded.incrementAndGet();
                    } catch (BizException ex) {
                        if (ex.getErrorCode() == ProductErrorCode.STOCK_NOT_ENOUGH) {
                            soldOut.incrementAndGet();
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

        assertEquals(10, succeeded.get());
        assertEquals(22, soldOut.get());
        Sku afterLock = skuMapper.selectById(skuId);
        assertEquals(10, afterLock.getStock());
        assertEquals(10, afterLock.getLockStock());

        // 释放其中一笔实际抢锁成功的订单，再测同一 orderSn 并发幂等锁与双次扣减幂等
        stockInnerService.release(new StockReleaseRequest(lockedOrders.get(0), List.of(new StockItemDTO(skuId, 1))));
        Sku afterRelease = skuMapper.selectById(skuId);
        assertEquals(9, afterRelease.getLockStock());

        // 同订单并发重复 lock(qty=1) 只能锁一次
        int dupThreads = 8;
        CountDownLatch dReady = new CountDownLatch(dupThreads);
        CountDownLatch dStart = new CountDownLatch(1);
        ExecutorService dPool = Executors.newFixedThreadPool(dupThreads);
        try {
            List<Future<?>> dFutures = new ArrayList<>();
            for (int i = 0; i < dupThreads; i++) {
                dFutures.add(dPool.submit(() -> {
                    dReady.countDown();
                    dStart.await(5, TimeUnit.SECONDS);
                    stockInnerService.lock(new StockLockRequest("IT-DUP-1", List.of(new StockItemDTO(skuId, 1))));
                    return null;
                }));
            }
            dReady.await(5, TimeUnit.SECONDS);
            dStart.countDown();
            for (Future<?> f : dFutures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            dPool.shutdownNow();
        }
        assertEquals(10, skuMapper.selectById(skuId).getLockStock());

        // 双次扣减只扣一次实物库存和销量
        stockInnerService.deduct("IT-DUP-1");
        stockInnerService.deduct("IT-DUP-1");
        Sku afterDeduct = skuMapper.selectById(skuId);
        assertEquals(9, afterDeduct.getStock());
        assertEquals(9, afterDeduct.getLockStock());
        assertEquals(1, afterDeduct.getSale());

        // 先释放占位，晚到 lock 必须被拒绝（防悬挂）
        stockInnerService.release(new StockReleaseRequest("IT-LATE-1", List.of(new StockItemDTO(skuId, 1))));
        BizException lateEx = assertThrows(BizException.class, () ->
                stockInnerService.lock(new StockLockRequest("IT-LATE-1", List.of(new StockItemDTO(skuId, 1)))));
        assertEquals(ProductErrorCode.STOCK_LOCK_CLOSED, lateEx.getErrorCode());
        StockLockRecord lateRecord = lockRecordMapper.selectOne(
                Wrappers.<StockLockRecord>lambdaQuery().eq(StockLockRecord::getOrderSn, "IT-LATE-1"));
        assertEquals(StockLockStatus.RELEASED, lateRecord.getStatus());
    }
}
