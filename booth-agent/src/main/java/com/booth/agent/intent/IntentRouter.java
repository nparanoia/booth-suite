package com.booth.agent.intent;

import com.booth.agent.session.SlotFiller;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * 规则场景路由：售前政策 / 查单 / 售后 / 取消 / 改地址 / 转人工。
 * 对否定句与资格疑问句做防护，避免误触发写操作。
 */
@Component
public class IntentRouter {

    private static final Pattern WRITE_NEGATION = Pattern.compile(
            "(?:先别|别|不要|不用|不想|先不|暂不|无需|不必|不)(?!了\\s*(?:取消|退|改))"
                    + "(?:帮我|给我)?(?:把[^，,。！？?!；;\\n]{0,30}|(?:这|那)?个?(?:订单|一单)\\s*[0-9]{0,32})?"
                    + "(?:去|再)?(?:取消|退货|退单|申请退货|申请售后|申请|改地址|修改地址|更改地址|换地址|换个地址)");
    private static final Pattern POST_NEGATION = Pattern.compile(
            "(?:取消|退货|退单|售后|改地址|修改地址|更改地址|换地址)[^，,。！？?!；;\\n]{0,12}"
                    + "(?:先算了|算了|先不用|不用了|先不办|不办了|暂不办理)");
    private static final Pattern POLITE_COMMAND = Pattern.compile(
            "(?:(?:请帮我|麻烦帮我|帮我|给我|请|麻烦|我要|我想马上|直接)(?:去)?"
                    + "(?:申请退货|申请售后|退货|退这一单|取消订单|取消这一单|取消|改地址|修改地址|更改地址|换个地址|换地址)"
                    + "|(?:地址改成|地址改为|把订单.{0,30}(?:取消|退货|地址改)))");
    private static final Pattern INQUIRY_ACTION = Pattern.compile(
            "(?:能不能|可不可以|是否可以|能否|是否|支不支持|怎么|如何|还可以|还能|可以|能|支持)"
                    + "[^，,。！？?!；;\\n]{0,12}(?:退货|售后|退|取消|改地址|修改地址|更改地址|换地址|换个地址)");
    private static final Pattern QUESTION_END = Pattern.compile(".*(?:吗|呢|\\?|？)\\s*$");

    public static boolean blocksWrite(String message) {
        String text = message == null ? "" : message.trim();
        return negatesWrite(text) || looksLikeInquiry(text);
    }

    public IntentDecision route(String message) {
        String text = message == null ? "" : message.trim();
        String orderSn = SlotFiller.extractOrderSn(text);

        if (containsAny(text, "转人工", "人工客服", "找店主", "打电话", "联系店主", "真人客服", "人工服务",
                "投诉", "12315", "消协", "骗人", "欺诈", "找经理")) {
            return new IntentDecision(IntentType.HUMAN, orderSn);
        }
        if (containsAny(text,
                "退货政策", "七天无理由", "7天无理由", "7 天无理由", "无理由",
                "退货规则", "退货条件", "退货怎么", "怎么退货", "换货", "退款时效", "怎么退", "如何退", "退换货",
                "运费险", "邮费", "运费", "怎么赔", "发票", "开票", "保修", "保修期", "三包",
                "价保", "保价", "降价", "退差", "差额", "秒杀",
                "优惠券", "积分", "原路退款", "部分退", "海外仓", "跨境", "关税",
                "门店", "自提", "批发", "代理", "破损", "摔坏", "压烂", "少件", "丢件", "补发", "发错", "漏发")
                && !(!blocksWrite(text) && (containsExplicitWriteCommand(text)
                || (containsAny(text, "申请", "改成", "改为") && orderSn != null)))) {
            return new IntentDecision(IntentType.POLICY, orderSn);
        }
        if (containsAny(text, "我的售后", "售后列表", "售后记录", "退货记录", "售后进度", "退货单", "售后单")) {
            return new IntentDecision(IntentType.RETURN_LIST, orderSn);
        }
        if (negatesWrite(text)) {
            return orderSn != null
                    ? new IntentDecision(IntentType.ORDER_QUERY, orderSn)
                    : new IntentDecision(IntentType.CHITCHAT, null);
        }
        if (looksLikeInquiry(text)) {
            if (orderSn != null) {
                return new IntentDecision(IntentType.ORDER_QUERY, orderSn);
            }
            if (containsAny(text, "退货", "售后", "换货", "运费险", "改地址", "修改地址", "地址", "优惠券", "发票", "退")) {
                return new IntentDecision(IntentType.POLICY, null);
            }
            return new IntentDecision(IntentType.CHITCHAT, null);
        }
        // 「地址改成…」须先于查单：否则带单号时会落到 ORDER_QUERY
        if (containsAny(text,
                "改地址", "修改地址", "更改地址", "换个地址", "换地址",
                "收货地址", "改收货", "改收件", "收件地址",
                "地址改成", "地址改为", "改成地址", "改到新地址", "更新地址")) {
            return new IntentDecision(IntentType.CHANGE_ADDRESS, orderSn);
        }
        if (containsAny(text, "取消订单", "取消这一单", "不要了取消", "帮我取消订单")
                || (orderSn != null && containsAny(text, "取消"))) {
            return new IntentDecision(IntentType.CANCEL_ORDER, orderSn);
        }
        if (containsAny(text, "申请退货", "申请售后", "退这一单", "帮我退货", "我要退货", "帮我退", "我要退")
                || (orderSn != null && containsAny(text, "退货", "售后"))) {
            return new IntentDecision(IntentType.AFTER_SALE, orderSn);
        }
        if (orderSn == null && containsAny(text, "我的订单", "最近订单", "订单列表", "全部订单", "所有订单", "买过什么", "查最近", "最近买了")) {
            return new IntentDecision(IntentType.ORDER_LIST, null);
        }
        if (orderSn != null || containsAny(text, "查订单", "订单详情", "订单进度", "物流", "发货了吗", "到哪了")) {
            return new IntentDecision(IntentType.ORDER_QUERY, orderSn);
        }
        if (orderSn == null && containsAny(text, "搜索商品", "查商品", "找商品", "推荐商品", "有什么商品", "卖什么",
                "有货吗", "还有货吗", "多少钱", "什么规格", "商品详情", "有没有卖", "有卖", "什么款", "哪个型号", "库存")) {
            return new IntentDecision(IntentType.PRODUCT_QUERY, null);
        }
        return new IntentDecision(IntentType.CHITCHAT, orderSn);
    }

    private static boolean containsExplicitWriteCommand(String text) {
        return containsAny(text,
                "申请退货", "申请售后", "帮我退货", "帮我退", "我要退货", "我要退",
                "帮我取消", "我要取消", "取消订单",
                "帮我改地址", "我要改地址", "改地址", "地址改成", "地址改为");
    }

    private static boolean negatesWrite(String text) {
        return WRITE_NEGATION.matcher(text).find()
                || POST_NEGATION.matcher(text).find()
                || text.contains("算了不")
                || text.contains("算了别");
    }

    private static boolean looksLikeInquiry(String text) {
        if (!negatesWrite(text) && POLITE_COMMAND.matcher(text).find()) {
            return false;
        }
        if (INQUIRY_ACTION.matcher(text).find()) {
            return true;
        }
        return QUESTION_END.matcher(text).matches()
                && containsAny(text, "退货", "退", "取消", "改地址", "修改地址", "换地址")
                && containsAny(text, "能", "可以", "支持", "条件", "规则", "行不行");
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    public record IntentDecision(IntentType type, String orderSn) {
    }
}
