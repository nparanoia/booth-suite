package com.booth.agent.intent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IntentRouterGuardTest {

    private static final String ORDER = "202610301234567890";
    private final IntentRouter router = new IntentRouter();

    @Test
    void negationsDoNotTriggerWriteIntents() {
        assertEquals(IntentType.ORDER_QUERY, router.route("订单 " + ORDER + " 先别取消").type());
        assertEquals(IntentType.CHITCHAT, router.route("先别取消订单").type());
        assertEquals(IntentType.CHITCHAT, router.route("不要退货了").type());
        assertEquals(IntentType.CHITCHAT, router.route("不用改地址").type());
        assertEquals(IntentType.ORDER_QUERY, router.route("订单 " + ORDER + " 算了不退了").type());
    }

    @Test
    void eligibilityQuestionsDoNotTriggerWriteIntents() {
        assertEquals(IntentType.ORDER_QUERY, router.route("订单 " + ORDER + " 能退货吗").type());
        assertEquals(IntentType.POLICY, router.route("买错了能退吗？").type());
        assertEquals(IntentType.CHITCHAT, router.route("可以取消吗？").type());
        assertEquals(IntentType.ORDER_QUERY, router.route("订单 " + ORDER + " 还能改地址吗").type());
        assertEquals(IntentType.POLICY, router.route("支持七天无理由退货吗").type());
    }

    @Test
    void genuineCommandsStillRouteToWriteIntents() {
        assertEquals(IntentType.CANCEL_ORDER, router.route("不要了取消订单 " + ORDER).type());
        assertEquals(IntentType.CANCEL_ORDER, router.route("取消订单 " + ORDER).type());
        assertEquals(IntentType.AFTER_SALE, router.route("给订单 " + ORDER + " 申请退货").type());
        assertEquals(IntentType.CHANGE_ADDRESS, router.route("把订单 " + ORDER + " 地址改成 北京市朝阳区测试路88号").type());
    }

    @Test
    void politeCommandsAndCrossClauseCommandsAreNotBlocked() {
        assertEquals(IntentType.CANCEL_ORDER, router.route("可以帮我取消订单 " + ORDER + " 吗").type());
        assertEquals(IntentType.CANCEL_ORDER, router.route("物流怎么不动了，帮我取消订单 " + ORDER).type());
        assertEquals(IntentType.AFTER_SALE, router.route("发错货了，我要申请退货").type());
        assertEquals(IntentType.POLICY, router.route("商品破损怎么处理").type());
    }

    @Test
    void splitAndPostNegationsAreStillBlocked() {
        assertEquals(IntentType.ORDER_QUERY, router.route("别给我把订单 " + ORDER + " 取消了").type());
        assertEquals(IntentType.CHITCHAT, router.route("取消订单先算了").type());
    }

    @Test
    void naturalPolicyQuestionsRouteToPolicyIntent() {
        assertEquals(IntentType.POLICY, router.route("7天无理由退货怎么算").type());
        assertEquals(IntentType.POLICY, router.route("寄回商品自己先出的邮费后面会报销吗").type());
        assertEquals(IntentType.POLICY, router.route("刚买完过两天降价了能退差额吗").type());
    }
}
