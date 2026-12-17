package com.booth.trade.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.common.core.exception.BizException;
import com.booth.trade.dto.HandleNoteRequest;
import com.booth.trade.entity.OrderReturnApply;
import com.booth.trade.enums.ReturnStatus;
import com.booth.trade.error.TradeErrorCode;
import com.booth.trade.mapper.OrderReturnApplyMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ReturnServiceTest {

    private OrderReturnApplyMapper mapper;
    private PaymentService paymentService;
    private ReturnService service;

    @BeforeEach
    void setUp() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), OrderReturnApply.class);
        mapper = mock(OrderReturnApplyMapper.class);
        paymentService = mock(PaymentService.class);
        service = new ReturnService(mapper, mock(OrderLifecycleService.class), paymentService);
    }

    @Test
    void receiveRefundsBeforeCompletingReturn() {
        OrderReturnApply apply = new OrderReturnApply();
        apply.setId(10L);
        apply.setOrderSn("ORD-10");
        apply.setReturnAmount(new BigDecimal("29.90"));
        apply.setStatus(ReturnStatus.RETURNING);

        when(mapper.selectById(10L)).thenReturn(apply);
        when(mapper.update(isNull(), any())).thenReturn(1);

        service.receive(10L, 1L, new HandleNoteRequest("验货通过"));

        InOrder order = inOrder(paymentService, mapper);
        order.verify(paymentService).refundForReturn("ORD-10", 10L, new BigDecimal("29.90"), 1L);
        order.verify(mapper).update(isNull(), any());
    }

    @Test
    void receiveDoesNotRefundWhenStatusNotReturning() {
        OrderReturnApply apply = new OrderReturnApply();
        apply.setId(11L);
        apply.setOrderSn("ORD-11");
        apply.setReturnAmount(new BigDecimal("19.90"));
        apply.setStatus(ReturnStatus.PENDING);

        when(mapper.selectById(11L)).thenReturn(apply);

        BizException ex = assertThrows(BizException.class, () -> service.receive(11L, 1L, null));
        assertEquals(TradeErrorCode.RETURN_STATUS_CHANGED, ex.getErrorCode());
        verify(paymentService, never()).refundForReturn(any(), any(), any());
        verify(paymentService, never()).refundForReturn(any(), any(), any(), any());
        verify(mapper, never()).update(isNull(), any());
    }
}
