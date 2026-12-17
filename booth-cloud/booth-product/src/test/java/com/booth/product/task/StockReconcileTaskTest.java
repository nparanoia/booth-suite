package com.booth.product.task;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.api.product.dto.StockReleaseRequest;
import com.booth.api.trade.OrderInnerClient;
import com.booth.api.trade.dto.OrderStatusDTO;
import com.booth.common.core.result.Result;
import com.booth.product.entity.StockLockRecord;
import com.booth.product.enums.StockLockStatus;
import com.booth.product.mapper.StockLockRecordMapper;
import com.booth.product.service.StockInnerService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StockReconcileTaskTest {

    private StockLockRecordMapper lockRecordMapper;
    private StockInnerService stockInnerService;
    private OrderInnerClient orderInnerClient;
    private StockReconcileTask task;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), StockLockRecord.class);
        lockRecordMapper = mock(StockLockRecordMapper.class);
        stockInnerService = mock(StockInnerService.class);
        orderInnerClient = mock(OrderInnerClient.class);
        task = new StockReconcileTask(lockRecordMapper, stockInnerService, orderInnerClient);
    }

    @Test
    void orphanedLockReleasedWhenOrderDoesNotExist() {
        StockLockRecord lock = record("ORD-ORPHAN", 10L, 2);
        when(lockRecordMapper.selectStuckOrderSns(anyInt(), any(), anyString(), anyInt()))
                .thenReturn(List.of("ORD-ORPHAN"));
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
    void orphanedScanDoesNotReleaseExistingWaitPayOrderAndCursorPaginates() {
        List<String> batch1Sns = new ArrayList<>();
        List<StockLockRecord> batch1Records = new ArrayList<>();
        for (int i = 1; i <= 100; i++) {
            String sn = String.format("ORD-WAIT-%03d", i);
            batch1Sns.add(sn);
            batch1Records.add(record(sn, 11L, 1));
            when(orderInnerClient.status(sn)).thenReturn(Result.ok(new OrderStatusDTO(true, 0)));
        }
        StockLockRecord orphan = record("ORD-Z-ORPHAN", 15L, 4);
        when(orderInnerClient.status("ORD-Z-ORPHAN")).thenReturn(Result.ok(new OrderStatusDTO(false, null)));
        when(lockRecordMapper.selectStuckOrderSns(anyInt(), any(), anyString(), anyInt()))
                .thenReturn(batch1Sns, List.of("ORD-Z-ORPHAN"));
        when(lockRecordMapper.selectList(any())).thenReturn(batch1Records, List.of(orphan));

        task.reconcileOrphanedLocks();

        verify(lockRecordMapper, times(2)).selectStuckOrderSns(anyInt(), any(), anyString(), anyInt());
        verify(stockInnerService, times(1)).release(argThat(req -> "ORD-Z-ORPHAN".equals(req.orderSn())));
        verify(stockInnerService, never()).deduct(any());
    }

    @Test
    void expiredScanReleasesClosedOrder() {
        StockLockRecord lock = record("ORD-CLOSED", 12L, 3);
        when(lockRecordMapper.selectStuckOrderSns(anyInt(), any(), anyString(), anyInt()))
                .thenReturn(List.of("ORD-CLOSED"));
        when(lockRecordMapper.selectList(any())).thenReturn(List.of(lock));
        when(orderInnerClient.status("ORD-CLOSED")).thenReturn(Result.ok(new OrderStatusDTO(true, 4)));

        task.reconcile();

        verify(stockInnerService).release(argThat(req -> "ORD-CLOSED".equals(req.orderSn())));
    }

    @Test
    void expiredScanDeductsPaidOrder() {
        StockLockRecord lock = record("ORD-PAID", 13L, 1);
        when(lockRecordMapper.selectStuckOrderSns(anyInt(), any(), anyString(), anyInt()))
                .thenReturn(List.of("ORD-PAID"));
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
