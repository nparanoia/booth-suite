package com.booth.user.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.booth.common.core.exception.BizException;
import com.booth.user.entity.Member;
import com.booth.user.entity.MemberIntegrationLog;
import com.booth.user.error.UserErrorCode;
import com.booth.user.mapper.MemberIntegrationLogMapper;
import com.booth.user.mapper.MemberMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IntegrationServiceTest {

    private MemberMapper memberMapper;
    private MemberIntegrationLogMapper logMapper;
    private IntegrationService service;

    @BeforeEach
    void setUp() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), Member.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(cfg, ""), MemberIntegrationLog.class);

        memberMapper = mock(MemberMapper.class);
        logMapper = mock(MemberIntegrationLogMapper.class);
        service = new IntegrationService(memberMapper, logMapper);
    }

    @Test
    void deductCreditsDebitsBalanceOnceAndRespectsAbortAndInsufficientBalance() {
        Member member = member(1L, 100);
        when(memberMapper.lockById(1L)).thenReturn(1L);
        when(memberMapper.selectById(1L)).thenReturn(member);
        when(logMapper.exists(any())).thenReturn(false, false);
        when(logMapper.insert(any(MemberIntegrationLog.class))).thenReturn(1);
        when(memberMapper.update(isNull(), any())).thenReturn(1);

        service.deduct(1L, "ORD-1", 40);

        verify(logMapper).insert(argThat((MemberIntegrationLog log) ->
                IntegrationService.ORDER_DEDUCT.equals(log.getBizType())
                        && log.getChangeAmount() == -40 && log.getBalanceAfter() == 60));
        verify(memberMapper).update(isNull(), any());

        when(logMapper.exists(any())).thenReturn(true);
        service.deduct(1L, "ORD-1", 40);
        verify(memberMapper, org.mockito.Mockito.times(1)).update(isNull(), any());

        when(logMapper.exists(any())).thenReturn(false, false);
        BizException low = assertThrows(BizException.class, () -> service.deduct(1L, "ORD-2", 200));
        assertEquals(UserErrorCode.INTEGRATION_NOT_ENOUGH, low.getErrorCode());
    }

    @Test
    void refundWritesAbortWhenNoDeductExistsAndRefundsWhenDeducted() {
        Member member = member(2L, 60);
        when(memberMapper.lockById(2L)).thenReturn(2L);
        when(memberMapper.selectById(2L)).thenReturn(member);

        // 尚未扣减：写 ORDER_ABORT 占位，不改余额
        when(logMapper.exists(any())).thenReturn(false, false, false);
        service.refund(2L, "ORD-NO-DEDUCT", 30);
        verify(logMapper).insert(argThat((MemberIntegrationLog log) ->
                IntegrationService.ORDER_ABORT.equals(log.getBizType()) && log.getChangeAmount() == 0));
        verify(memberMapper, never()).update(isNull(), any());

        // 已有扣减：正常退回积分
        when(logMapper.exists(any())).thenReturn(false, true);
        when(memberMapper.update(isNull(), any())).thenReturn(1);
        service.refund(2L, "ORD-DEDUCTED", 30);
        verify(logMapper).insert(argThat((MemberIntegrationLog log) ->
                IntegrationService.ORDER_REFUND.equals(log.getBizType())
                        && log.getChangeAmount() == 30 && log.getBalanceAfter() == 90));
        verify(memberMapper).update(isNull(), any());
        verify(logMapper).update(isNull(), any());
    }

    @Test
    void rewardCreditsOnceAndSkipsDuplicate() {
        Member member = member(3L, 20);
        when(memberMapper.lockById(3L)).thenReturn(3L);
        when(memberMapper.selectById(3L)).thenReturn(member);
        when(logMapper.exists(any())).thenReturn(false, true);
        when(memberMapper.update(isNull(), any())).thenReturn(1);

        service.reward(3L, "ORD-REW", 15);
        service.reward(3L, "ORD-REW", 15);

        verify(logMapper, org.mockito.Mockito.times(1))
                .insert(argThat((MemberIntegrationLog log) ->
                        IntegrationService.ORDER_REWARD.equals(log.getBizType())));
        verify(memberMapper, org.mockito.Mockito.times(1)).update(isNull(), any());
    }

    private static Member member(long id, int integration) {
        Member m = new Member();
        m.setId(id);
        m.setIntegration(integration);
        return m;
    }
}
