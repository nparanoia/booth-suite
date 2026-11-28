package com.booth.product.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.booth.product.entity.Product;
import com.booth.product.entity.Sku;
import com.booth.product.enums.PublishStatus;
import com.booth.product.mapper.ProductMapper;
import com.booth.product.mapper.SkuMapper;
import com.booth.product.vo.ProductDetailVO;
import com.booth.product.vo.SkuVO;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 覆盖多实例缓存广播、分布式锁令牌释放与动态库存短缓存行为。
 */
class ProductViewCacheTest {

    @BeforeEach
    void initTableInfo() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), Product.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), Sku.class);
    }

    @Test
    void remoteMessageDropsLocalDetail() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(values.get(anyString())).thenReturn(null);

        ProductViewCache cache = new ProductViewCache(redis, new ObjectMapper(),
                mock(ProductMapper.class), mock(SkuMapper.class));
        AtomicInteger loads = new AtomicInteger();
        cache.detail(8L, () -> {
            loads.incrementAndGet();
            return null;
        });
        cache.detail(8L, () -> {
            loads.incrementAndGet();
            return null;
        });
        assertThat(loads).hasValue(1);

        cache.onRemote("p:8");
        cache.detail(8L, () -> {
            loads.incrementAndGet();
            return null;
        });
        assertThat(loads).hasValue(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void loadDetailUsesRandomLockTokenAndLuaUnlockInsteadOfRawDelete() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(values.get(anyString())).thenReturn(null);
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenReturn(1L);

        ProductViewCache cache = new ProductViewCache(redis, new ObjectMapper(),
                mock(ProductMapper.class), mock(SkuMapper.class));
        cache.detail(12L, () -> null);

        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(values).setIfAbsent(eq("booth:product:lock:detail:12"), tokenCaptor.capture(), eq(Duration.ofSeconds(5)));
        String token = tokenCaptor.getValue();
        assertThat(token).isNotBlank().isNotEqualTo("1");

        verify(redis).execute(any(RedisScript.class), eq(List.of("booth:product:lock:detail:12")), eq(token));
        verify(redis, never()).delete("booth:product:lock:detail:12");
    }

    @Test
    @SuppressWarnings("unchecked")
    void repeatedDetailReadsReuseSnapshotCacheUntilStockEvicted() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
        when(values.get(anyString())).thenReturn(null);

        ProductMapper productMapper = mock(ProductMapper.class);
        SkuMapper skuMapper = mock(SkuMapper.class);
        Product product = new Product();
        product.setId(9L);
        product.setPublishStatus(PublishStatus.ON_SHELF);
        product.setSale(5);
        Product updatedProduct = new Product();
        updatedProduct.setId(9L);
        updatedProduct.setPublishStatus(PublishStatus.ON_SHELF);
        updatedProduct.setSale(8);
        when(productMapper.selectOne(any())).thenReturn(product, updatedProduct);

        Sku sku1 = new Sku();
        sku1.setId(901L);
        sku1.setProductId(9L);
        sku1.setStock(20);
        sku1.setLockStock(2);
        sku1.setSale(5);
        Sku sku2 = new Sku();
        sku2.setId(901L);
        sku2.setProductId(9L);
        sku2.setStock(17);
        sku2.setLockStock(2);
        sku2.setSale(8);
        when(skuMapper.selectList(any())).thenReturn(List.of(sku1), List.of(sku2));

        ProductViewCache cache = new ProductViewCache(redis, new ObjectMapper(), productMapper, skuMapper);
        ProductDetailVO base = sampleDetail(9L, 901L);
        AtomicInteger loads = new AtomicInteger();

        ProductDetailVO first = cache.detail(9L, () -> {
            loads.incrementAndGet();
            return base;
        });
        ProductDetailVO second = cache.detail(9L, () -> {
            loads.incrementAndGet();
            return base;
        });

        assertThat(loads).hasValue(1);
        assertThat(first.sale()).isEqualTo(5);
        assertThat(first.skus().get(0).availableStock()).isEqualTo(18);
        assertThat(second.skus().get(0).availableStock()).isEqualTo(18);
        verify(productMapper, times(1)).selectOne(any());
        verify(skuMapper, times(1)).selectList(any());

        cache.onRemote("s:9");
        ProductDetailVO third = cache.detail(9L, () -> {
            loads.incrementAndGet();
            return base;
        });

        assertThat(loads).hasValue(1);
        assertThat(third.sale()).isEqualTo(8);
        assertThat(third.skus().get(0).availableStock()).isEqualTo(15);
        verify(productMapper, times(2)).selectOne(any());
    }

    private static ProductDetailVO sampleDetail(Long id, Long skuId) {
        return new ProductDetailVO(
                id, 1L, 1L, 1L, "SN-9", "示例商品", "副标题", null, List.of(), "关键词", null,
                BigDecimal.TEN, BigDecimal.TEN, "件", BigDecimal.ONE, 0, 0, PublishStatus.ON_SHELF,
                true, false, 0, "品牌", "分类", List.of(),
                List.of(new SkuVO(skuId, "SKU-1", List.of(), BigDecimal.TEN, null, 20, null, null, null, 0)));
    }
}
