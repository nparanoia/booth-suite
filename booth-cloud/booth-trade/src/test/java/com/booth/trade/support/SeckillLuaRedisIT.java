package com.booth.trade.support;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 Redis 7.4 容器执行 Lua 预占/幂等归还脚本的并发集成测试。
 */
@Testcontainers
class SeckillLuaRedisIT {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4"))
            .withExposedPorts(6379);

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redis;
    private SeckillScripts scripts;

    @BeforeEach
    void setUp() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration(
                REDIS.getHost(), REDIS.getMappedPort(6379));
        connectionFactory = new LettuceConnectionFactory(config);
        connectionFactory.afterPropertiesSet();
        redis = new StringRedisTemplate(connectionFactory);
        redis.afterPropertiesSet();
        scripts = new SeckillScripts(redis);
    }

    @AfterEach
    void tearDown() {
        if (connectionFactory != null) {
            connectionFactory.destroy();
        }
    }

    @Test
    void luaReservePreventsOversellAndRevertGuardsIdempotencyAndZombieKeys() throws Exception {
        long skuId = 1001L;
        long now = System.currentTimeMillis();
        redis.opsForValue().set(SeckillKeys.stock(skuId), "10");
        redis.opsForHash().putAll(SeckillKeys.info(skuId), Map.of(
                "start", String.valueOf(now - 60_000L),
                "end", String.valueOf(now + 60_000L),
                "limit", "1"));

        int threads = 50;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final long memberId = 2000L + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    long code = scripts.reserve(skuId, memberId, 1, 600);
                    if (code == 1L) {
                        accepted.incrementAndGet();
                    } else if (code == -4L) {
                        soldOut.incrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            for (Future<?> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(10, accepted.get());
        assertEquals(40, soldOut.get());
        assertEquals("0", redis.opsForValue().get(SeckillKeys.stock(skuId)));
        assertEquals(10L, redis.opsForHash().size(SeckillKeys.bought(skuId)));

        // 找到中签会员验证重复抢购被拒绝（-3），以及幂等归还
        long winnerId = Long.parseLong(String.valueOf(
                redis.opsForHash().keys(SeckillKeys.bought(skuId)).iterator().next()));
        assertEquals(-3L, scripts.reserve(skuId, winnerId, 1, 600));
        assertTrue(scripts.revert(skuId, winnerId, 1, "req-revert-1", 600));
        assertFalse(scripts.revert(skuId, winnerId, 1, "req-revert-1", 600));
        assertEquals("1", redis.opsForValue().get(SeckillKeys.stock(skuId)));

        // stock 键失效后归还不得复活僵尸键
        redis.delete(SeckillKeys.stock(skuId));
        assertFalse(scripts.revert(skuId, winnerId, 1, "req-revert-zombie", 600));
        assertNull(redis.opsForValue().get(SeckillKeys.stock(skuId)));
    }
}
