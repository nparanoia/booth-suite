package com.booth.search.service;

import com.booth.api.product.ProductSearchClient;
import com.booth.api.product.dto.ProductSearchDocDTO;
import com.booth.api.product.dto.ProductSearchExportDTO;
import com.booth.common.core.result.Result;
import com.booth.search.support.SearchIndexNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IndexRebuildServiceTest {

    private StringRedisTemplate redis;
    private ValueOperations<String, String> values;
    private ProductIndexService indexService;
    private ProductSearchClient searchClient;
    private IndexRebuildService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        indexService = mock(ProductIndexService.class);
        searchClient = mock(ProductSearchClient.class);
        service = new IndexRebuildService(redis, indexService, searchClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rebuildUsesUuidLockTokenIndexTtlAndLuaUnlock() {
        when(values.setIfAbsent(eq(SearchIndexNames.REBUILD_LOCK), anyString(), eq(Duration.ofMinutes(10))))
                .thenReturn(true);
        when(indexService.createIndex()).thenReturn("booth_product_2");
        ProductSearchDocDTO doc = new ProductSearchDocDTO(
                10L, true, 1L, "Item", "Sub", "kw", 1L, 2L, "B", "C", BigDecimal.TEN, 1, null, 100L, List.of());
        when(searchClient.export(0L, 200)).thenReturn(Result.ok(new ProductSearchExportDTO(List.of(doc), 10L, false)));
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenReturn(1L);

        service.rebuild();

        ArgumentCaptor<String> tokenCaptor = ArgumentCaptor.forClass(String.class);
        verify(values).setIfAbsent(eq(SearchIndexNames.REBUILD_LOCK), tokenCaptor.capture(), eq(Duration.ofMinutes(10)));
        String token = tokenCaptor.getValue();
        assertNotNull(token);
        assertNotEquals("1", token);

        verify(values).set(SearchIndexNames.REBUILD_INDEX, "booth_product_2", Duration.ofMinutes(15));
        verify(redis).expire(SearchIndexNames.REBUILD_LOCK, Duration.ofMinutes(10));
        verify(redis).expire(SearchIndexNames.REBUILD_INDEX, Duration.ofMinutes(15));
        verify(indexService).switchAlias("booth_product_2");
        verify(redis).delete(SearchIndexNames.REBUILD_INDEX);
        verify(redis).execute(any(RedisScript.class), eq(List.of(SearchIndexNames.REBUILD_LOCK)), eq(token));
        verify(redis, never()).delete(SearchIndexNames.REBUILD_LOCK);
    }

    @Test
    @SuppressWarnings("unchecked")
    void rebuildDeletesCreatedIndexAndUnlocksOnFailure() {
        when(values.setIfAbsent(eq(SearchIndexNames.REBUILD_LOCK), anyString(), eq(Duration.ofMinutes(10))))
                .thenReturn(true);
        when(indexService.createIndex()).thenReturn("booth_product_bad");
        when(searchClient.export(0L, 200)).thenThrow(new IllegalStateException("product down"));
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenReturn(1L);

        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> service.rebuild());
        assertEquals("product down", ex.getMessage());

        verify(indexService).deleteIndexQuietly("booth_product_bad");
        verify(redis).delete(SearchIndexNames.REBUILD_INDEX);
        verify(redis).execute(any(RedisScript.class), eq(List.of(SearchIndexNames.REBUILD_LOCK)), anyString());
    }
}
