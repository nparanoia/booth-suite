package com.booth.product.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.booth.product.entity.Product;
import com.booth.product.entity.Sku;
import com.booth.product.enums.PublishStatus;
import com.booth.product.mapper.ProductMapper;
import com.booth.product.mapper.SkuMapper;
import com.booth.product.vo.CategoryTreeVO;
import com.booth.product.vo.ProductDetailVO;
import com.booth.product.vo.SkuVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * 前台商品详情和分类树的两级缓存。
 * 内存缓存 30 秒，Redis 10 分钟再加最多 2 分钟的随机时间。
 * 不存在的商品缓存空值 60 秒。同一个 key 同时失效时只有一个请求回源，分布式锁带随机令牌并用 Lua 校验归属后释放。
 * 可售库存、销量与上架状态采用 3 秒本地 / 5 秒 Redis 短缓存，并在库存变更或上下架时主动失效。
 */
@Slf4j
@Service
public class ProductViewCache {

    public static final String CHANNEL = "booth:product:cache";
    private static final String DETAIL_PREFIX = "booth:product:detail:";
    private static final String SNAPSHOT_PREFIX = "booth:product:snapshot:";
    private static final String TREE_KEY = "booth:product:category-tree";
    private static final String NIL = "nil";
    private static final Duration NIL_TTL = Duration.ofSeconds(60);
    private static final Duration LOCAL_TTL = Duration.ofSeconds(30);
    private static final Duration SNAPSHOT_LOCAL_TTL = Duration.ofSeconds(3);
    private static final Duration SNAPSHOT_REDIS_TTL = Duration.ofSeconds(5);
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final ProductMapper productMapper;
    private final SkuMapper skuMapper;
    private final Cache<Long, Optional<ProductDetailVO>> details = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(LOCAL_TTL)
            .build();
    private final Cache<Long, StockSnapshot> snapshots = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(SNAPSHOT_LOCAL_TTL)
            .build();
    private final Cache<String, List<CategoryTreeVO>> trees = Caffeine.newBuilder()
            .maximumSize(4)
            .expireAfterWrite(LOCAL_TTL)
            .build();

    public ProductViewCache(StringRedisTemplate redis, ObjectMapper objectMapper,
                            ProductMapper productMapper, SkuMapper skuMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.productMapper = productMapper;
        this.skuMapper = skuMapper;
    }

    public ProductDetailVO detail(Long id, Supplier<ProductDetailVO> loader) {
        Optional<ProductDetailVO> cached = details.getIfPresent(id);
        if (cached == null) {
            cached = readDetail(id);
            if (cached != null) {
                details.put(id, cached);
            }
        }
        if (cached == null) {
            cached = loadDetail(id, loader);
        }
        return cached.isEmpty() ? null : overlay(cached.get());
    }

    public List<CategoryTreeVO> categoryTree(Supplier<List<CategoryTreeVO>> loader) {
        List<CategoryTreeVO> local = trees.getIfPresent(TREE_KEY);
        if (local != null) {
            return local;
        }
        List<CategoryTreeVO> cached = readTree();
        if (cached != null) {
            trees.put(TREE_KEY, cached);
            return cached;
        }
        return loadTree(loader);
    }

    public void evictProduct(Long id) {
        details.invalidate(id);
        snapshots.invalidate(id);
        try {
            redis.delete(DETAIL_PREFIX + id);
            redis.delete(SNAPSHOT_PREFIX + id);
            redis.convertAndSend(CHANNEL, "p:" + id);
        } catch (RuntimeException e) {
            log.warn("删除商品详情缓存失败，id={}", id, e);
        }
    }

    public void evictStock(Long productId) {
        if (productId == null) {
            return;
        }
        snapshots.invalidate(productId);
        try {
            redis.delete(SNAPSHOT_PREFIX + productId);
            redis.convertAndSend(CHANNEL, "s:" + productId);
        } catch (RuntimeException e) {
            log.warn("删除商品库存快照缓存失败，productId={}", productId, e);
        }
    }

    public void evictCategoryTree() {
        trees.invalidateAll();
        try {
            redis.delete(TREE_KEY);
            redis.convertAndSend(CHANNEL, "c");
        } catch (RuntimeException e) {
            log.warn("删除分类树缓存失败", e);
        }
    }

    /**
     * 其他实例收到广播后只清自己的内存缓存。Redis 已经由发出广播的实例删过，这里再删会把刚写回去的新值清掉。
     */
    public void onRemote(String body) {
        if (body == null) {
            return;
        }
        if (body.startsWith("p:")) {
            Long id = parseId(body.substring(2));
            if (id != null) {
                details.invalidate(id);
                snapshots.invalidate(id);
            }
        } else if (body.startsWith("s:")) {
            Long id = parseId(body.substring(2));
            if (id != null) {
                snapshots.invalidate(id);
            }
        } else if ("c".equals(body)) {
            trees.invalidateAll();
        }
    }

    private Long parseId(String raw) {
        try {
            return Long.valueOf(raw);
        } catch (NumberFormatException e) {
            log.warn("忽略格式异常的缓存失效消息，payload={}", raw);
            return null;
        }
    }

    private Optional<ProductDetailVO> loadDetail(Long id, Supplier<ProductDetailVO> loader) {
        String lockKey = "booth:product:lock:detail:" + id;
        String lockToken = UUID.randomUUID().toString();
        Boolean lockResult = tryLock(lockKey, lockToken);
        boolean locked = Boolean.TRUE.equals(lockResult);
        if (Boolean.FALSE.equals(lockResult)) {
            Optional<ProductDetailVO> waited = waitDetail(id);
            if (waited != null) {
                return waited;
            }
        }
        try {
            log.info("商品详情回源，id={}", id);
            ProductDetailVO loaded = loader.get();
            writeDetail(id, loaded);
            return loaded == null ? Optional.empty() : Optional.of(loaded);
        } finally {
            if (locked) {
                unlock(lockKey, lockToken);
            }
        }
    }

    private List<CategoryTreeVO> loadTree(Supplier<List<CategoryTreeVO>> loader) {
        String lockKey = "booth:product:lock:tree";
        String lockToken = UUID.randomUUID().toString();
        Boolean lockResult = tryLock(lockKey, lockToken);
        boolean locked = Boolean.TRUE.equals(lockResult);
        if (Boolean.FALSE.equals(lockResult)) {
            List<CategoryTreeVO> waited = waitTree();
            if (waited != null) {
                return waited;
            }
        }
        try {
            List<CategoryTreeVO> loaded = loader.get();
            writeTree(loaded);
            return loaded;
        } finally {
            if (locked) {
                unlock(lockKey, lockToken);
            }
        }
    }

    private Boolean tryLock(String lockKey, String lockToken) {
        try {
            return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lockKey, lockToken, Duration.ofSeconds(5)));
        } catch (RuntimeException e) {
            log.warn("获取缓存回源锁失败，直接回源，key={}", lockKey, e);
            return null;
        }
    }

    private void unlock(String lockKey, String lockToken) {
        try {
            redis.execute(UNLOCK_SCRIPT, List.of(lockKey), lockToken);
        } catch (RuntimeException e) {
            log.warn("释放缓存回源锁失败，key={}", lockKey, e);
        }
    }

    private Optional<ProductDetailVO> waitDetail(Long id) {
        for (int i = 0; i < 20; i++) {
            pause();
            Optional<ProductDetailVO> local = details.getIfPresent(id);
            if (local != null) {
                return local;
            }
            Optional<ProductDetailVO> cached = readDetail(id);
            if (cached != null) {
                details.put(id, cached);
                return cached;
            }
        }
        return null;
    }

    private List<CategoryTreeVO> waitTree() {
        for (int i = 0; i < 20; i++) {
            pause();
            List<CategoryTreeVO> local = trees.getIfPresent(TREE_KEY);
            if (local != null) {
                return local;
            }
            List<CategoryTreeVO> cached = readTree();
            if (cached != null) {
                trees.put(TREE_KEY, cached);
                return cached;
            }
        }
        return null;
    }

    private void writeDetail(Long id, ProductDetailVO loaded) {
        details.put(id, loaded == null ? Optional.empty() : Optional.of(loaded));
        Duration ttl = loaded == null ? NIL_TTL : Duration.ofMinutes(10).plusSeconds(ThreadLocalRandom.current().nextInt(121));
        try {
            redis.opsForValue().set(DETAIL_PREFIX + id, loaded == null ? NIL : toJson(loaded), ttl);
        } catch (RuntimeException e) {
            log.warn("写入商品详情缓存失败，id={}", id, e);
        }
    }

    private void writeTree(List<CategoryTreeVO> loaded) {
        trees.put(TREE_KEY, loaded);
        try {
            redis.opsForValue().set(TREE_KEY, toJson(loaded),
                    Duration.ofMinutes(10).plusSeconds(ThreadLocalRandom.current().nextInt(121)));
        } catch (RuntimeException e) {
            log.warn("写入分类树缓存失败", e);
        }
    }

    /**
     * 缺失返回 null，缓存的空值返回 Optional.empty()，两者不能混。
     */
    private Optional<ProductDetailVO> readDetail(Long id) {
        try {
            String json = redis.opsForValue().get(DETAIL_PREFIX + id);
            if (json == null) {
                return null;
            }
            if (NIL.equals(json)) {
                return Optional.empty();
            }
            try {
                return Optional.of(objectMapper.readValue(json, ProductDetailVO.class));
            } catch (JsonProcessingException e) {
                deleteQuietly(DETAIL_PREFIX + id);
                return null;
            }
        } catch (RuntimeException e) {
            log.warn("读取商品详情缓存失败，降级回源，id={}", id, e);
            return null;
        }
    }

    private List<CategoryTreeVO> readTree() {
        try {
            String json = redis.opsForValue().get(TREE_KEY);
            if (json == null) {
                return null;
            }
            try {
                return objectMapper.readValue(json, new TypeReference<List<CategoryTreeVO>>() {
                });
            } catch (JsonProcessingException e) {
                deleteQuietly(TREE_KEY);
                return null;
            }
        } catch (RuntimeException e) {
            log.warn("读取分类树缓存失败，降级回源", e);
            return null;
        }
    }

    /**
     * 详情正文走长缓存，库存/销量/上架状态优先读短 TTL 快照（3 秒本地 + 5 秒 Redis），未命中再查数据库。
     * 通过 Caffeine 单 key 原子加载避免本地快照失效时的并发击穿；商品已下架时在 lambda 外清掉缓存。
     */
    private ProductDetailVO overlay(ProductDetailVO cached) {
        StockSnapshot snapshot = snapshots.get(cached.id(), id -> {
            StockSnapshot remote = readSnapshot(id);
            if (remote != null) {
                return remote;
            }
            StockSnapshot loaded = loadSnapshot(id);
            if (loaded != null) {
                writeSnapshotToRedis(id, loaded);
            }
            return loaded;
        });
        if (snapshot == null || snapshot.publishStatus() != PublishStatus.ON_SHELF) {
            evictProduct(cached.id());
            return null;
        }
        Map<Long, SkuSnapshot> skuSnapshots = snapshot.skus() == null ? Map.of() : snapshot.skus();
        List<SkuVO> freshSkus = cached.skus() == null ? List.of() : cached.skus().stream().map(vo -> {
            SkuSnapshot s = skuSnapshots.get(vo.id());
            if (s == null) {
                return vo.withStock(0, vo.sale() == null ? 0 : vo.sale());
            }
            return vo.withStock(s.availableStock(), s.sale());
        }).toList();
        return cached.fresh(snapshot.sale(), freshSkus);
    }

    private StockSnapshot loadSnapshot(Long productId) {
        Product product = productMapper.selectOne(Wrappers.<Product>lambdaQuery()
                .select(Product::getId, Product::getSale, Product::getPublishStatus)
                .eq(Product::getId, productId));
        if (product == null || product.getPublishStatus() != PublishStatus.ON_SHELF) {
            return null;
        }
        Map<Long, SkuSnapshot> skuMap = skuMapper.selectList(Wrappers.<Sku>lambdaQuery()
                        .select(Sku::getId, Sku::getStock, Sku::getLockStock, Sku::getSale)
                        .eq(Sku::getProductId, productId))
                .stream()
                .collect(Collectors.toMap(Sku::getId, sku -> {
                    int available = (sku.getStock() == null || sku.getLockStock() == null) ? 0 : sku.availableStock();
                    int sale = sku.getSale() == null ? 0 : sku.getSale();
                    return new SkuSnapshot(available, sale);
                }));
        return new StockSnapshot(product.getPublishStatus(), product.getSale(), skuMap);
    }

    private StockSnapshot readSnapshot(Long productId) {
        try {
            String json = redis.opsForValue().get(SNAPSHOT_PREFIX + productId);
            if (json == null) {
                return null;
            }
            try {
                return objectMapper.readValue(json, StockSnapshot.class);
            } catch (JsonProcessingException e) {
                deleteQuietly(SNAPSHOT_PREFIX + productId);
                return null;
            }
        } catch (RuntimeException e) {
            log.warn("读取商品库存快照缓存失败，降级查库，productId={}", productId, e);
            return null;
        }
    }

    private void writeSnapshotToRedis(Long productId, StockSnapshot snapshot) {
        try {
            redis.opsForValue().set(SNAPSHOT_PREFIX + productId, toJson(snapshot), SNAPSHOT_REDIS_TTL);
        } catch (RuntimeException e) {
            log.warn("写入商品库存快照缓存失败，productId={}", productId, e);
        }
    }

    private void deleteQuietly(String key) {
        try {
            redis.delete(key);
        } catch (RuntimeException ignored) {
            // ignore Redis delete error on fallback
        }
    }

    private record SkuSnapshot(int availableStock, int sale) {
    }

    private record StockSnapshot(PublishStatus publishStatus, Integer sale, Map<Long, SkuSnapshot> skus) {
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("缓存序列化失败", e);
        }
    }

    private static void pause() {
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
