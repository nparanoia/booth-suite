package com.booth.agent.chat;

import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.intent.IntentRouter;
import com.booth.agent.intent.IntentType;
import com.booth.agent.session.ConversationMemory;
import com.booth.agent.session.SessionService;
import com.booth.agent.session.SlotFiller;
import com.booth.agent.session.StoredTurn;
import com.booth.agent.session.TurnResolver;
import com.booth.agent.tool.RunSignal;
import com.booth.agent.tool.StepLog;
import com.booth.agent.tool.ToolContext;
import com.booth.agent.tool.ToolEvents;
import com.booth.agent.tool.ToolExecutor;
import com.booth.agent.tool.ToolNames;
import com.booth.agent.tool.TurnGuard;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 没有模型密钥时的降级：规则选一个白名单工具，仍走同一套步数和错误分类。 */
@Service
public class RuleChatService {

    private final IntentRouter intentRouter;
    private final ToolExecutor executor;
    private final SessionService sessionService;
    private final BoothAgentProperties properties;

    public RuleChatService(IntentRouter intentRouter, ToolExecutor executor, SessionService sessionService,
                           BoothAgentProperties properties) {
        this.intentRouter = intentRouter;
        this.executor = executor;
        this.sessionService = sessionService;
        this.properties = properties;
    }

    public ChatResponse chat(String token, ChatRequest request, String conversationId) {
        return chat(token, request, conversationId, RunSignal.NONE, ToolEvents.QUIET);
    }

    public ChatResponse chat(String token, ChatRequest request, String conversationId,
                             RunSignal run, ToolEvents events) {
        return chat(token, token, request, conversationId, run, events);
    }

    public ChatResponse chat(String token, String memberKey, ChatRequest request, String conversationId,
                             RunSignal run, ToolEvents events) {
        if (run != null && run.cancelled()) {
            return ChatViews.build("rule", IntentType.CHITCHAT.name(), conversationId, "已取消，未提交售后。",
                    null, List.of(), List.of(), "CANCELLED");
        }
        ConversationMemory memory = sessionService.load(memberKey, conversationId);
        IntentRouter.IntentDecision decision = TurnResolver.resolve(
                intentRouter.route(request.message()),
                request.message(),
                memory);
        if (decision.type() == IntentType.CHITCHAT) {
            return ChatViews.build("rule", IntentType.CHITCHAT.name(), conversationId, ChatViews.CHITCHAT,
                    null, List.of(), List.of(), null);
        }
        if (decision.type() == IntentType.HUMAN) {
            if (!properties.agent().skills().humanTransferEnabled()) {
                return ChatViews.build("rule", IntentType.HUMAN.name(), conversationId,
                        "当前未开通电话转人工，请继续在对话中说明问题。", null, List.of(), List.of(), null);
            }
            return runTool(token, memberKey, conversationId, request.message(), run, events,
                    ToolNames.TRANSFER_HUMAN, Map.of(), decision.type());
        }
        if (decision.type() == IntentType.CHANGE_ADDRESS) {
            if (!properties.agent().skills().changeAddressEnabled()) {
                return ChatViews.build("rule", IntentType.CHANGE_ADDRESS.name(), conversationId,
                        "改地址技能暂未开启。如需人工协助请说「转人工」。", null, List.of(), List.of(), null);
            }
            if (decision.orderSn() == null) {
                return ChatViews.build("rule", IntentType.CHANGE_ADDRESS.name(), conversationId,
                        "【改地址·步骤1/3】请提供待发货订单号，或从订单详情点「找客服」自动带单。",
                        null, List.of(), List.of(), null);
            }
            Map<String, Object> address = SlotFiller.extractAddressArgs(request.message());
            if (!address.containsKey("receiverName") || !address.containsKey("receiverPhone")
                    || !address.containsKey("receiverDetailAddress")) {
                return ChatViews.build("rule", IntentType.CHANGE_ADDRESS.name(), conversationId,
                        "【改地址】订单 " + decision.orderSn()
                                + " 已关联。请按格式补充：收货人张三 手机13800138000 地址上海市浦东新区xx路1号（核对后将生成确认卡供您确认）",
                        null, List.of(), List.of(), null);
            }
            Map<String, Object> args = new LinkedHashMap<>(address);
            args.put("orderSn", decision.orderSn());
            return runTool(token, memberKey, conversationId, request.message(), run, events,
                    ToolNames.PREPARE_CHANGE_ADDRESS, args, decision.type());
        }
        if (decision.type() == IntentType.AFTER_SALE && decision.orderSn() == null) {
            return ChatViews.build("rule", IntentType.AFTER_SALE.name(), conversationId,
                    "【售后】请提供订单号，或从订单详情进入客服自动带单。核对后将生成确认卡供您确认。",
                    null, List.of(), List.of(), null);
        }
        String tool = switch (decision.type()) {
            case POLICY -> ToolNames.SEARCH_POLICY;
            case ORDER_QUERY -> ToolNames.QUERY_ORDER;
            case ORDER_LIST -> ToolNames.LIST_ORDERS;
            case PRODUCT_QUERY -> ToolNames.SEARCH_PRODUCTS;
            case RETURN_LIST -> ToolNames.LIST_RETURNS;
            case AFTER_SALE -> ToolNames.PREPARE_RETURN;
            case CANCEL_ORDER -> ToolNames.PREPARE_CANCEL;
            case CHANGE_ADDRESS, HUMAN, CHITCHAT -> throw new IllegalStateException("已分支处理");
        };
        Map<String, Object> args = new LinkedHashMap<>();
        if (ToolNames.SEARCH_POLICY.equals(tool)) {
            args.put("question", rewritePolicyFollowUp(request.message(), memory));
        }
        if (ToolNames.SEARCH_PRODUCTS.equals(tool)) {
            args.put("keyword", extractProductKeyword(request.message()));
        }
        if (decision.orderSn() != null
                && (ToolNames.QUERY_ORDER.equals(tool)
                || ToolNames.PREPARE_RETURN.equals(tool)
                || ToolNames.PREPARE_CANCEL.equals(tool))) {
            args.put("orderSn", decision.orderSn());
        }
        if (ToolNames.PREPARE_RETURN.equals(tool)) {
            Long itemId = SlotFiller.extractOrderItemId(request.message());
            if (itemId != null) {
                args.put("orderItemId", itemId);
            }
        }
        return runTool(token, memberKey, conversationId, request.message(), run, events, tool, args, decision.type());
    }

    private ChatResponse runTool(String token, String memberKey, String conversationId, String message, RunSignal run,
                                 ToolEvents events, String tool, Map<String, Object> args, IntentType intent) {
        ToolContext context = new ToolContext(token, memberKey, conversationId, message, run, events);
        TurnGuard guard = executor.newTurn();
        StepLog step = executor.run(guard, tool, args, context);
        String reply = step.reply();
        String stopped = step.terminal() ? step.errorKind() : null;
        if (step.confirm() != null && stopped == null) {
            stopped = "CONFIRM_REQUIRED";
        }
        return ChatViews.build("rule", intent.name(), conversationId, reply,
                step.confirm(), step.sources(), List.of(step), stopped);
    }

    private static String rewritePolicyFollowUp(String message, ConversationMemory memory) {
        String text = message == null ? "" : message.trim();
        if (memory == null || text.length() > 12 || !containsAnaphora(text)) {
            return text;
        }
        List<StoredTurn> turns = memory.turns();
        for (int i = turns.size() - 1; i >= 0; i--) {
            StoredTurn turn = turns.get(i);
            if (!"user".equals(turn.role()) || turn.text() == null) {
                continue;
            }
            for (String topic : List.of("秒杀", "优惠券", "运费险", "发票", "保修", "三包", "价保", "保价", "换货", "七天无理由", "7天无理由", "定制", "破损")) {
                if (turn.text().contains(topic) && !text.contains(topic)) {
                    return topic + " " + text;
                }
            }
        }
        return text;
    }

    private static boolean containsAnaphora(String text) {
        return text.contains("那") || text.contains("这个") || text.contains("它")
                || text.contains("这种") || text.contains("这件") || text.contains("这单");
    }

    private static String extractProductKeyword(String message) {
        if (message == null) {
            return "推荐";
        }
        String cleaned = message
                .replaceAll("(搜索商品|查商品|找商品|推荐商品|有什么商品|卖什么|还有货吗|有货吗|多少钱|什么规格|商品详情|有没有卖|有没有|有卖|有库存吗|库存|请问|店里|你们|帮忙|帮我|查一下|看看|一下)", " ")
                .replaceAll("[，,。！？?!；;\\s]+", " ")
                .trim();
        if (cleaned.isBlank()) {
            return "推荐";
        }
        return cleaned.length() <= 32 ? cleaned : cleaned.substring(0, 32);
    }
}
