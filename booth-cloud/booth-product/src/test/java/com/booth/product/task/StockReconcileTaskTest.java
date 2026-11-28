package com.booth.product.task;

import com.booth.api.product.dto.StockReleaseRequest;
import com.booth.api.trade.OrderInnerClient;
import com.booth.api.trade.dto.OrderStatusDTO;
import com.booth.common.core.result.Result;
import com.booth.product.entity.StockLockRecord;
import com.booth.product.enums.StockLockStatus;
import com.booth.product.mapper.StockLockRecordMapper;
import com.booth.product.service.StockInnerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StockReconcileTaskTest {

    private StockLockRecordMapper lockRecordMapper;
    private StockInnerService stockInnerService;
    private OrderInnerClient orderInnerClient;
    private StockReconcileTask task;

    @BeforeEach
    void setUp() {
        lockRecordMapper = mock(StockLockRecordMapper.class);
        stockInnerService = mock(StockInnerService.class);
        orderInnerClient = mock(OrderInnerClient.class);
        task = new StockReconcileTask(lockRecordMapper, stockInnerService, orderInnerClient);
    }

    @Test
    void orphanedLockReleasedWhenOrderDoesNotExist() {
        StockLockRecord lock = record("ORD-ORPHAN", 10L, 2);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(lock));
        when(orderInnerClient.status("ORD-ORPHAN")).thenReturn(Result.ok(new OrderStatusDTO(false, null)));

        task.reconcileOrphanedLocks();

        verify(stockInnerService).release(argThat((StockReleaseRequest req) ->
                "ORD-ORPHAN".equals(req.orderSn())
                        && req.items().size() == 1
                        && req.items().get(0).skuId().equals(10L)
                        && req.items().get(0).quantity() == 2));
        verify(stockInnerService, never()).deduct(any());
    }

    @Test
    void orphanedScanDoesNotReleaseExistingWaitPayOrder() {
        StockLockRecord lock = record("ORD-WAITPAY", 11L, 1);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(lock));
        when(orderInnerClient.status("ORD-WAITPAY")).thenReturn(Result.ok(new OrderStatusDTO(true, 0)));

        task.reconcileOrphanedLocks();

        verify(stockInnerService, never()).release(any());
        verify(stockInnerService, never()).deduct(any());
    }

    @Test
    void expiredScanReleasesClosedOrder() {
        StockLockRecord lock = record("ORD-CLOSED", 12L, 3);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(lock));
        when(orderInnerClient.status("ORD-CLOSED")).thenReturn(Result.ok(new OrderStatusDTO(true, 4)));

        task.reconcile();

        verify(stockInnerService).release(argThat(req -> "ORD-CLOSED".equals(req.orderSn())));
    }

    @Test
    void expiredScanDeductsPaidOrder() {
        StockLockRecord lock = record("ORD-PAID", 13L, 1);
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(lock));
        when(orderInnerClient.status("ORD-PAID")).thenReturn(Result.ok(new OrderStatusDTO(true, 1)));

        task.reconcile();

        verify(stockInnerService).deduct("ORD-PAID");
        verify(stockInnerService, never()).release(any());
    }

    private static StockLockRecord record(String orderSn, long skuId, int quantity) {
        StockLockRecord record = new StockLockRecord();
        record.setOrderSn(orderSn);
        record.setSkuId(skuId);
        record.setQuantity(quantity);
        record.setStatus(StockLockStatus.LOCKED);
        return record;
    }
}
