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
import com.booth.agent.write.WriteCircuitState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 校验通过后生成退货确认卡；真正提交须由用户点击确认卡触发。 */
@Component
public class PrepareReturnTool implements AgentTool {

    private final StoreApi storeApi;
    private final ConfirmService confirmService;
    private final WriteCircuitState circuitState;

    public PrepareReturnTool(StoreApi storeApi, ConfirmService confirmService, BoothAgentProperties properties) {
        this(storeApi, confirmService, new WriteCircuitState(properties));
    }

    @Autowired
    public PrepareReturnTool(StoreApi storeApi, ConfirmService confirmService, WriteCircuitState circuitState) {
        this.storeApi = storeApi;
        this.confirmService = confirmService;
        this.circuitState = circuitState;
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
                "reason", Schemas.string("退货原因（可选，不超过 64 字；用户明确要求退货但未说明原因时可留空，系统默认按七天无理由生成确认卡）")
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
        if (circuitState.isOpen()) {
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
        String receiveTimeRaw = OrderJson.text(data, "receiveTime");
        LocalDateTime receivedAt = parseDateTime(receiveTimeRaw);
        String reason = Args.text(args, "reason");
        if (!StringUtils.hasText(reason)) {
            reason = inferReason(context.message());
        }
        boolean overSevenDays = receivedAt != null
                && receivedAt.plusDays(7).isBefore(LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        if (overSevenDays && !isDefectReason(reason, context.message())) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 30605,
                    "该订单签收时间（" + receiveTimeRaw + "）已超过 7 天无理由退货期限；如属商品质量或破损问题，请说明具体情况后重新申请，或转人工客服协助处理。");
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
        ConfirmTicket ticket = confirmService.create(
                context.memberKey(),
                WriteActionType.APPLY_RETURN.name(),
                orderSn,
                itemId,
                reason,
                "由智能客服提交",
                context.conversationId()
        );
        String summary = "订单 " + orderSn + " 明细 " + itemId
                + (StringUtils.hasText(productName) ? "（" + productName + "）" : "")
                + "，原因「" + reason + "」"
                + (overSevenDays ? "（签收已超 7 天，按质量问题提交审核）" : "");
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

    private static String inferReason(String message) {
        if (!StringUtils.hasText(message)) {
            return "七天无理由";
        }
        if (message.contains("破损") || message.contains("摔坏") || message.contains("损坏")) {
            return "商品破损";
        }
        if (message.contains("发错") || message.contains("错发")) {
            return "商家发错货";
        }
        if (message.contains("少件") || message.contains("漏发")) {
            return "少件漏发";
        }
        if (message.contains("质量") || message.contains("故障")) {
            return "质量问题";
        }
        return "七天无理由";
    }

    private static boolean isDefectReason(String reason, String message) {
        String combined = (reason == null ? "" : reason) + " " + (message == null ? "" : message);
        return combined.contains("质量")
                || combined.contains("破损")
                || combined.contains("损坏")
                || combined.contains("故障")
                || combined.contains("坏")
                || combined.contains("发错")
                || combined.contains("错发")
                || combined.contains("少件")
                || combined.contains("漏发");
    }

    private static LocalDateTime parseDateTime(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim();
        for (DateTimeFormatter fmt : List.of(
                DateTimeFormatter.ISO_LOCAL_DATE_TIME,
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))) {
            try {
                return LocalDateTime.parse(text, fmt);
            } catch (DateTimeParseException ignored) {
                // try next
            }
        }
        return null;
    }
}
