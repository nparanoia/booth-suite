package com.booth.product.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.api.product.dto.StockItemDTO;
import com.booth.api.product.dto.StockLockRequest;
import com.booth.api.product.dto.StockReleaseRequest;
import com.booth.common.core.exception.BizException;
import com.booth.product.entity.Product;
import com.booth.product.entity.Sku;
import com.booth.product.entity.StockLockRecord;
import com.booth.product.enums.StockLockStatus;
import com.booth.product.error.ProductErrorCode;
import com.booth.product.mapper.ProductMapper;
import com.booth.product.mapper.SkuMapper;
import com.booth.product.mapper.StockLockRecordMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StockInnerServiceTest {

    private SkuMapper skuMapper;
    private ProductMapper productMapper;
    private StockLockRecordMapper lockRecordMapper;
    private ProductViewCache viewCache;
    private StockInnerService service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), StockLockRecord.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), Sku.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), Product.class);

        skuMapper = mock(SkuMapper.class);
        productMapper = mock(ProductMapper.class);
        lockRecordMapper = mock(StockLockRecordMapper.class);
        viewCache = mock(ProductViewCache.class);

        TransactionTemplate txTemplate = mock(TransactionTemplate.class);
        doAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<TransactionStatus> callback = inv.getArgument(0);
            callback.accept(mock(TransactionStatus.class));
            return null;
        }).when(txTemplate).executeWithoutResult(any());

        service = new StockInnerService(skuMapper, productMapper, lockRecordMapper, txTemplate, viewCache);
    }

    @Test
    void lockRetriesOnDuplicateKeyAndRejectsWhenReleasedPlaceholderExists() {
        Sku sku = new Sku();
        sku.setId(100L);
        sku.setProductId(10L);
        Product product = new Product();
        product.setId(10L);
        product.setPublishStatus(com.booth.product.enums.PublishStatus.ON_SHELF);

        StockLockRecord released = new StockLockRecord();
        released.setSkuId(100L);
        released.setQuantity(2);
        released.setStatus(StockLockStatus.RELEASED);

        when(lockRecordMapper.selectList(any())).thenReturn(List.of(), List.of(released));
        when(skuMapper.selectByIds(any())).thenReturn(List.of(sku));
        when(productMapper.selectByIds(any())).thenReturn(List.of(product));
        when(lockRecordMapper.insert(any(StockLockRecord.class))).thenThrow(new DuplicateKeyException("dup"));

        BizException ex = assertThrows(BizException.class,
                () -> service.lock(new StockLockRequest("ORD-RACE-1", List.of(new StockItemDTO(100L, 2)))));

        assertEquals(ProductErrorCode.STOCK_LOCK_CLOSED, ex.getErrorCode());
    }

    @Test
    void lockRetriesOnDuplicateKeyAndReturnsIdempotentlyWhenSameLockCommitted() {
        Sku sku = new Sku();
        sku.setId(100L);
        sku.setProductId(10L);
        Product product = new Product();
        product.setId(10L);
        product.setPublishStatus(com.booth.product.enums.PublishStatus.ON_SHELF);

        StockLockRecord locked = new StockLockRecord();
        locked.setSkuId(100L);
        locked.setQuantity(2);
        locked.setStatus(StockLockStatus.LOCKED);

        when(lockRecordMapper.selectList(any())).thenReturn(List.of(), List.of(locked));
        when(skuMapper.selectByIds(any())).thenReturn(List.of(sku));
        when(productMapper.selectByIds(any())).thenReturn(List.of(product));
        when(lockRecordMapper.insert(any(StockLockRecord.class))).thenThrow(new DuplicateKeyException("dup"));

        service.lock(new StockLockRequest("ORD-RACE-2", List.of(new StockItemDTO(100L, 2))));
        verify(lockRecordMapper, org.mockito.Mockito.times(2)).selectList(any());
    }

    @Test
    void releaseRetriesOnDuplicateKeyEvictsStockAndReleasesLockedRow() {
        StockLockRecord locked = new StockLockRecord();
        locked.setId(55L);
        locked.setSkuId(100L);
        locked.setQuantity(2);
        locked.setStatus(StockLockStatus.LOCKED);

        Sku sku = new Sku();
        sku.setId(100L);
        sku.setProductId(10L);

        when(lockRecordMapper.selectList(any())).thenReturn(List.of(), List.of(locked));
        when(lockRecordMapper.insert(any(StockLockRecord.class))).thenThrow(new DuplicateKeyException("dup"));
        when(lockRecordMapper.update(isNull(), any())).thenReturn(1);
        when(skuMapper.update(isNull(), any())).thenReturn(1);
        when(skuMapper.selectByIds(any())).thenReturn(List.of(sku));

        service.release(new StockReleaseRequest("ORD-RACE-3", List.of(new StockItemDTO(100L, 2))));

        verify(skuMapper).update(isNull(), any());
        verify(viewCache).evictStock(10L);
    }

    @Test
    void deductRejectsMissingOrReleasedAndDeductsLockedIdempotently() {
        when(lockRecordMapper.selectList(any())).thenReturn(List.of());
        BizException missing = assertThrows(BizException.class, () -> service.deduct("ORD-EMPTY"));
        assertEquals(ProductErrorCode.STOCK_LOCK_CONFLICT, missing.getErrorCode());

        StockLockRecord released = new StockLockRecord();
        released.setId(1L);
        released.setSkuId(100L);
        released.setQuantity(2);
        released.setStatus(StockLockStatus.RELEASED);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(released));
        BizException relEx = assertThrows(BizException.class, () -> service.deduct("ORD-REL"));
        assertEquals(ProductErrorCode.STOCK_LOCK_CONFLICT, relEx.getErrorCode());

        StockLockRecord locked = new StockLockRecord();
        locked.setId(2L);
        locked.setSkuId(100L);
        locked.setQuantity(2);
        locked.setStatus(StockLockStatus.LOCKED);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(locked));
        when(lockRecordMapper.update(isNull(), any())).thenReturn(0);
        when(lockRecordMapper.selectById(2L)).thenReturn(released);
        BizException raceRel = assertThrows(BizException.class, () -> service.deduct("ORD-RACE-REL"));
        assertEquals(ProductErrorCode.STOCK_LOCK_CONFLICT, raceRel.getErrorCode());

        StockLockRecord deducted = new StockLockRecord();
        deducted.setId(2L);
        deducted.setSkuId(100L);
        deducted.setQuantity(2);
        deducted.setStatus(StockLockStatus.DEDUCTED);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(deducted));
        service.deduct("ORD-DONE");

        Sku sku = new Sku();
        sku.setId(100L);
        sku.setProductId(10L);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(locked));
        when(lockRecordMapper.update(isNull(), any())).thenReturn(1);
        when(skuMapper.update(isNull(), any())).thenReturn(1);
        when(skuMapper.selectById(100L)).thenReturn(sku);
        when(productMapper.update(isNull(), any())).thenReturn(1);

        service.deduct("ORD-OK");

        verify(productMapper).update(isNull(), any());
        verify(viewCache).evictStock(10L);
    }
}
