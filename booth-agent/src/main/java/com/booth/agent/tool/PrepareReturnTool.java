package com.booth.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.store.StoreApi;
import com.booth.agent.write.WriteActionType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 校验通过后生成退货确认卡；真正提交须由用户点击确认卡触发。 */
@Component
public class PrepareReturnTool implements AgentTool {

    private final StoreApi storeApi;
    private final ConfirmService confirmService;
    private final BoothAgentProperties properties;

    public PrepareReturnTool(StoreApi storeApi, ConfirmService confirmService, BoothAgentProperties properties) {
        this.storeApi = storeApi;
        this.confirmService = confirmService;
        this.properties = properties;
    }

    @Override
    public String name() {
        return ToolNames.PREPARE_RETURN;
    }

    @Override
    public String description() {
        return "核对已完成订单的退货条件并生成退货确认卡（不会直接提交到商城，需用户在确认卡点确认）。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        Map<String, Object> properties = Map.of(
                "orderSn", Schemas.string("订单号"),
                "orderItemId", Schemas.integer("订单明细 id，多件商品时必填"),
                "reason", Schemas.string("退货原因，不超过 64 字")
        );
        return Schemas.object(properties, List.of("orderSn"));
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("orderItemId", "orderSn", "reason");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public boolean requiresConfirm() {
        return true;
    }

    @Override
    public String validate(Map<String, Object> args) {
        String orderSnError = Args.requireOrderSn(args);
        if (orderSnError != null) {
            return orderSnError;
        }
        String reasonError = Args.checkReason(args);
        if (reasonError != null) {
            return reasonError;
        }
        if (Args.present(args, "orderItemId") && Args.positiveLong(args.get("orderItemId")) == null) {
            return "订单明细 id 必须是正整数";
        }
        return null;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        if (properties.agent().governance().writeCircuitOpen()) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 50301,
                    "写操作暂时关闭（熔断），请稍后再试或致电店主");
        }
        String orderSn = Args.text(args, "orderSn");
        JsonNode data = storeApi.getOrder(context.memberToken(), orderSn);
        if (data == null || !data.isObject()) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 40401, "未查到订单");
        }
        if (!OrderJson.completed(data.get("status"))) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 30604,
                    "只有已完成的订单可以申请退货，当前状态：" + OrderJson.statusLabel(data.get("status")) + "。");
        }
        JsonNode items = data.path("items");
        List<JsonNode> validItems = collectValidItems(items);
        if (validItems.isEmpty()) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 40004, "订单没有可退明细。");
        }
        Long orderItemId = Args.present(args, "orderItemId") ? Args.positiveLong(args.get("orderItemId")) : null;
        if (orderItemId == null && validItems.size() > 1) {
            return new ToolResult(buildItemSelectionPrompt(orderSn, validItems), null, List.of());
        }
        JsonNode chosen;
        if (orderItemId == null) {
            chosen = validItems.get(0);
        } else {
            chosen = findById(validItems, orderItemId);
            if (chosen == null) {
                throw ToolExecutionException.ready(ToolErrorKind.PARAM, 400, "订单里没有这件商品，请换一个明细编号。");
            }
        }
        long itemId = chosen.path("id").asLong();
        String productName = OrderJson.text(chosen, "productName");
        String reason = Args.text(args, "reason");
        if (!StringUtils.hasText(reason)) {
            reason = context.message() != null && context.message().contains("质量") ? "质量问题" : "七天无理由";
        }
        ConfirmTicket ticket = confirmService.create(
                context.memberToken(),
                WriteActionType.APPLY_RETURN.name(),
                orderSn,
                itemId,
                reason,
                "由智能客服提交",
                context.conversationId()
        );
        String summary = "订单 " + orderSn + " 明细 " + itemId
                + (StringUtils.hasText(productName) ? "（" + productName + "）" : "")
                + "，原因「" + reason + "」";
        ChatResponse.ConfirmCard card = new ChatResponse.ConfirmCard(
                ticket.ticketId(), WriteActionType.APPLY_RETURN.name(), orderSn, itemId, reason, summary);
        return new ToolResult(
                "【售后·待确认】" + summary + "\n请核对无误后点击下方确认卡中的「确认提交」按钮。",
                card,
                List.of()
        );
    }

    private static List<JsonNode> collectValidItems(JsonNode items) {
        List<JsonNode> list = new ArrayList<>();
        if (items == null || !items.isArray()) {
            return list;
        }
        for (JsonNode item : items) {
            if (item.path("id").isNumber()) {
                list.add(item);
            }
        }
        return list;
    }

    private static JsonNode findById(List<JsonNode> items, long id) {
        for (JsonNode item : items) {
            if (item.path("id").asLong() == id) {
                return item;
            }
        }
        return null;
    }

    private static String buildItemSelectionPrompt(String orderSn, List<JsonNode> items) {
        StringBuilder sb = new StringBuilder();
        sb.append("订单 ").append(orderSn).append(" 包含多件商品，请说明要退哪一件（回复「退货 明细编号 <编号>」）：\n");
        for (int i = 0; i < items.size(); i++) {
            JsonNode item = items.get(i);
            long id = item.path("id").asLong();
            String name = OrderJson.text(item, "productName");
            String qty = OrderJson.text(item, "quantity");
            String amount = OrderJson.text(item, "realAmount");
            if (amount == null) {
                amount = OrderJson.text(item, "price");
            }
            sb.append(i + 1).append(". 明细编号 ").append(id);
            if (StringUtils.hasText(name)) {
                sb.append(" · ").append(name);
            }
            if (StringUtils.hasText(qty)) {
                sb.append(" ×").append(qty);
            }
            if (StringUtils.hasText(amount)) {
                sb.append("（").append(amount).append(" 元）");
            }
            if (i + 1 < items.size()) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }
}
