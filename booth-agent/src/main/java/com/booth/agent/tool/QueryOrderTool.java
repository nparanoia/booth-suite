package com.booth.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.store.StoreApi;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

@Component
public class QueryOrderTool implements AgentTool {

    private final StoreApi storeApi;

    public QueryOrderTool(StoreApi storeApi) {
        this.storeApi = storeApi;
    }

    @Override
    public String name() {
        return ToolNames.QUERY_ORDER;
    }

    @Override
    public String description() {
        return "查询当前登录会员自己的订单状态和物流。订单不属于该会员时商城会拒绝，不要重试。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        return Schemas.object(Map.of("orderSn", Schemas.string("订单号")), List.of("orderSn"));
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("orderSn");
    }

    @Override
    public String validate(Map<String, Object> args) {
        return Args.requireOrderSn(args);
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        String orderSn = Args.text(args, "orderSn");
        JsonNode data = storeApi.getOrder(context.memberToken(), orderSn);
        if (data == null || data.isNull() || !data.isObject()) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 40401, "未查到订单");
        }
        String status = OrderJson.statusLabel(data.get("status"));
        String payAmount = OrderJson.text(data, "payAmount");
        String deliveryCompany = OrderJson.text(data, "deliveryCompany");
        String deliverySn = OrderJson.text(data, "deliverySn");
        StringBuilder reply = new StringBuilder();
        reply.append("订单 ").append(orderSn).append(" 状态：").append(status);
        if (payAmount != null) {
            reply.append("，实付 ").append(payAmount).append(" 元");
        }
        reply.append("。");
        if (StringUtils.hasText(deliveryCompany) || StringUtils.hasText(deliverySn)) {
            reply.append("物流：")
                    .append(deliveryCompany == null ? "" : deliveryCompany)
                    .append(" ")
                    .append(deliverySn == null ? "" : deliverySn)
                    .append("。");
        } else {
            reply.append("暂无物流单号（可能尚未发货）。");
        }
        String receiveTime = OrderJson.text(data, "receiveTime");
        if (StringUtils.hasText(receiveTime)) {
            reply.append("签收时间：").append(receiveTime).append("。");
        }
        JsonNode items = data.get("items");
        if (items != null && items.isArray() && !items.isEmpty()) {
            reply.append("\n商品明细：");
            int index = 1;
            for (JsonNode item : items) {
                reply.append('\n').append(index++).append(". ");
                if (item.path("id").isNumber()) {
                    reply.append("明细编号 ").append(item.path("id").asLong());
                }
                String productName = OrderJson.text(item, "productName");
                if (StringUtils.hasText(productName)) {
                    reply.append(item.path("id").isNumber() ? " · " : "").append(productName);
                }
                String specs = formatSpecs(item.get("specs"));
                if (StringUtils.hasText(specs)) {
                    reply.append("[").append(specs).append("]");
                }
                String qty = OrderJson.text(item, "quantity");
                if (StringUtils.hasText(qty)) {
                    reply.append(" ×").append(qty);
                }
                String amount = OrderJson.text(item, "realAmount");
                if (amount == null) {
                    amount = OrderJson.text(item, "price");
                }
                if (StringUtils.hasText(amount)) {
                    reply.append("（").append(amount).append(" 元）");
                }
            }
        }
        return new ToolResult(reply.toString(), null, List.of());
    }

    private static String formatSpecs(JsonNode specs) {
        if (specs == null || !specs.isArray() || specs.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode spec : specs) {
            String name = OrderJson.text(spec, "name");
            String value = OrderJson.text(spec, "value");
            if (StringUtils.hasText(value)) {
                if (!sb.isEmpty()) {
                    sb.append("/");
                }
                if (StringUtils.hasText(name)) {
                    sb.append(name).append(":");
                }
                sb.append(value);
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }
}
