package com.booth.user.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.api.trade.OrderInnerClient;
import com.booth.api.trade.dto.OrderStatusDTO;
import com.booth.common.core.result.Result;
import com.booth.user.entity.MemberIntegrationLog;
import com.booth.user.mapper.MemberIntegrationLogMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IntegrationRepairServiceTest {

    private MemberIntegrationLogMapper logMapper;
    private IntegrationService integrationService;
    private OrderInnerClient orderInnerClient;
    private IntegrationRepairService service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), MemberIntegrationLog.class);
        logMapper = mock(MemberIntegrationLogMapper.class);
        integrationService = mock(IntegrationService.class);
        orderInnerClient = mock(OrderInnerClient.class);
        service = new IntegrationRepairService(logMapper, integrationService, orderInnerClient);
    }

    @Test
    void refundClosedOrMissingMarksPaidReconciledAndAdvancesPastWaitPay() {
        List<MemberIntegrationLog> batch1 = new ArrayList<>();
        for (long i = 1; i <= 50; i++) {
            batch1.add(deduct(i, 100L + i, "ORD-WAIT-" + i, 20));
            when(orderInnerClient.status("ORD-WAIT-" + i)).thenReturn(Result.ok(new OrderStatusDTO(true, 0)));
        }
        MemberIntegrationLog paid = deduct(51L, 201L, "ORD-PAID-51", 30);
        MemberIntegrationLog closed = deduct(52L, 202L, "ORD-CLOSED-52", 40);
        MemberIntegrationLog missing = deduct(53L, 203L, "ORD-MISS-53", 50);

        when(orderInnerClient.status("ORD-PAID-51")).thenReturn(Result.ok(new OrderStatusDTO(true, 1)));
        when(orderInnerClient.status("ORD-CLOSED-52")).thenReturn(Result.ok(new OrderStatusDTO(true, 4)));
        when(orderInnerClient.status("ORD-MISS-53")).thenReturn(Result.ok(new OrderStatusDTO(false, null)));
        when(logMapper.selectList(any())).thenReturn(batch1, List.of(paid, closed, missing));

        service.refundClosedOrMissing();

        verify(logMapper, times(2)).selectList(any());
        // 已支付 + 已关闭 + 不存在共 3 条被标记为 reconciled=true；50 条 WAIT_PAY 不标记也不阻塞游标
        verify(logMapper, times(3)).update(isNull(), any());
        verify(integrationService).refund(202L, "ORD-CLOSED-52", 40);
        verify(integrationService).refund(203L, "ORD-MISS-53", 50);
    }

    private static MemberIntegrationLog deduct(long id, long memberId, String bizNo, int amount) {
        MemberIntegrationLog log = new MemberIntegrationLog();
        log.setId(id);
        log.setMemberId(memberId);
        log.setBizNo(bizNo);
        log.setBizType(IntegrationService.ORDER_DEDUCT);
        log.setChangeAmount(-amount);
        log.setReconciled(false);
        return log;
    }
}
