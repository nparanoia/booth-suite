package com.booth.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.store.StoreApi;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 免单号发现最近订单列表（支持按订单状态可选过滤）。 */
@Component
public class ListOrdersTool implements AgentTool {

    private final StoreApi storeApi;

    public ListOrdersTool(StoreApi storeApi) {
        this.storeApi = storeApi;
    }

    @Override
    public String name() {
        return ToolNames.LIST_ORDERS;
    }

    @Override
    public String description() {
        return "查看当前登录会员最近的订单列表（包含订单号、状态、实付金额与下单时间），用户未给出订单号时可先用它定位订单。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        return Schemas.object(Map.of(
                "status", Schemas.string("可选订单状态：WAIT_PAY / WAIT_DELIVER / DELIVERED / COMPLETED / CLOSED"),
                "limit", Schemas.integer("返回条数上限（1 到 10，默认 5）")
        ), List.of());
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("limit", "status");
    }

    @Override
    public String validate(Map<String, Object> args) {
        if (Args.present(args, "limit")) {
            Long limit = Args.positiveLong(args.get("limit"));
            if (limit == null || limit > 20) {
                return "limit 必须是 1 到 20 之间的整数";
            }
        }
        return null;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        String normalizedStatus = normalizeStatus(Args.text(args, "status"));
        Long requestedLimit = Args.present(args, "limit") ? Args.positiveLong(args.get("limit")) : null;
        int limit = requestedLimit == null ? 5 : (int) Math.max(1L, Math.min(10L, requestedLimit));
        JsonNode data = storeApi.listOrders(context.memberToken(), normalizedStatus, limit);
        JsonNode rows = extractList(data);
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return new ToolResult("未查到符合条件的订单记录。", null, List.of());
        }
        StringBuilder reply = new StringBuilder("您最近的订单如下：");
        int count = 0;
        for (JsonNode row : rows) {
            if (count >= limit) {
                break;
            }
            String orderSn = OrderJson.text(row, "orderSn");
            if (!StringUtils.hasText(orderSn)) {
                continue;
            }
            count++;
            String status = OrderJson.statusLabel(row.get("status"));
            String payAmount = OrderJson.text(row, "payAmount");
            String createTime = OrderJson.text(row, "createTime");
            reply.append('\n').append(count).append(". 订单号 ").append(orderSn)
                    .append(" · ").append(status);
            if (StringUtils.hasText(payAmount)) {
                reply.append(" · 实付 ").append(payAmount).append(" 元");
            }
            if (StringUtils.hasText(createTime)) {
                reply.append("（").append(createTime).append("）");
            }
        }
        if (count == 0) {
            return new ToolResult("未查到符合条件的订单记录。", null, List.of());
        }
        reply.append("\n如需查看物流、商品明细或申请售后，可告知具体订单号或说「查第几单」。");
        return new ToolResult(reply.toString(), null, List.of());
    }

    private static JsonNode extractList(JsonNode data) {
        if (data == null || data.isNull()) {
            return null;
        }
        if (data.isArray()) {
            return data;
        }
        for (String key : List.of("list", "records", "items")) {
            JsonNode candidate = data.get(key);
            if (candidate != null && candidate.isArray()) {
                return candidate;
            }
        }
        return null;
    }

    private static String normalizeStatus(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        String text = raw.trim();
        String upper = text.toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "WAIT_PAY", "待付款" -> "WAIT_PAY";
            case "WAIT_DELIVER", "待发货" -> "WAIT_DELIVER";
            case "DELIVERED", "已发货" -> "DELIVERED";
            case "COMPLETED", "已完成" -> "COMPLETED";
            case "CLOSED", "已关闭" -> "CLOSED";
            default -> null;
        };
    }
}
