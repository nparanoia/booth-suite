package com.booth.agent.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.store.StoreApi;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** 按 booth-cloud 的业务码说话：别人的订单是 HTTP 200 语义下的 30201，不是再试一次就能成功。 */
public final class FakeStore implements StoreApi {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public final String ownerToken = "member-a";
    public final String orderSn = "202610301234567890";
    public volatile String status = "COMPLETED";
    public volatile String receiveTime;
    public volatile boolean unauthorized;
    public final AtomicInteger gets = new AtomicInteger();
    public final AtomicInteger lists = new AtomicInteger();
    public final AtomicInteger applies = new AtomicInteger();
    public final AtomicInteger cancels = new AtomicInteger();
    public final AtomicInteger receiverUpdates = new AtomicInteger();
    public final AtomicInteger timeoutsLeft = new AtomicInteger();
    public final AtomicInteger applyTimeoutsLeft = new AtomicInteger();
    public volatile boolean applyTimeoutAfterSideEffect;
    public final AtomicInteger cancelTimeoutsLeft = new AtomicInteger();
    public volatile boolean cancelTimeoutAfterSideEffect;
    public final AtomicInteger receiverTimeoutsLeft = new AtomicInteger();
    public volatile boolean receiverTimeoutAfterSideEffect;
    public volatile boolean applyReturnAlreadyExists;
    public volatile Runnable beforeApplyHook;

    public volatile List<Map<String, Object>> customItems = List.of();
    public volatile List<Map<String, Object>> customOrders = List.of();
    public volatile List<Map<String, Object>> customProducts = List.of();
    public volatile Map<String, Object> customProductDetail;
    public final AtomicInteger orderLists = new AtomicInteger();
    public final AtomicInteger productSearches = new AtomicInteger();
    public final AtomicInteger productDetails = new AtomicInteger();
    public final Map<String, String> receiver = new ConcurrentHashMap<>();
    public final List<Map<String, Object>> createdReturns = new CopyOnWriteArrayList<>();

    public volatile Map<String, Object> lastApply;
    public volatile Map<String, Object> lastReceiver;

    @Override
    public JsonNode getOrder(String token, String orderSn) {
        gets.incrementAndGet();
        int pending = timeoutsLeft.getAndUpdate(value -> value > 0 ? value - 1 : 0);
        if (pending > 0) {
            throw ToolExecutionException.booth(ToolErrorKind.TIMEOUT, 504, "商城响应超时");
        }
        if (unauthorized) {
            throw ToolExecutionException.booth(ToolErrorKind.AUTH, 401, "未登录或登录已过期");
        }
        if (!ownerToken.equals(token) || !this.orderSn.equals(orderSn)) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 30201, "订单不存在");
        }
        ObjectNode node = JsonNodeFactory.instance.objectNode();
        node.put("orderSn", this.orderSn);
        node.put("status", status);
        node.put("payAmount", "12.34");
        if (receiveTime != null) {
            node.put("receiveTime", receiveTime);
        }
        receiver.forEach(node::put);
        ArrayNode items = node.putArray("items");
        if (customItems == null || customItems.isEmpty()) {
            items.addObject().put("id", 1001);
        } else {
            for (Map<String, Object> item : customItems) {
                ObjectNode obj = items.addObject();
                item.forEach((k, v) -> {
                    if (v instanceof Number num) {
                        obj.put(k, num.longValue());
                    } else if (v != null) {
                        obj.put(k, v.toString());
                    }
                });
            }
        }
        return node;
    }

    @Override
    public JsonNode listReturns(String token) {
        lists.incrementAndGet();
        ArrayNode array = JsonNodeFactory.instance.arrayNode();
        for (Map<String, Object> ret : createdReturns) {
            ObjectNode obj = array.addObject();
            ret.forEach((k, v) -> {
                if (v instanceof Number num) {
                    obj.put(k, num.longValue());
                } else if (v != null) {
                    obj.put(k, v.toString());
                }
            });
        }
        return array;
    }

    @Override
    public JsonNode applyReturn(String token, String orderSn, Map<String, Object> body) {
        applies.incrementAndGet();
        lastApply = body;
        Runnable hook = beforeApplyHook;
        if (hook != null) {
            hook.run();
        }
        if (applyReturnAlreadyExists) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 30602, "该商品已申请过售后");
        }
        int pending = applyTimeoutsLeft.getAndUpdate(v -> v > 0 ? v - 1 : 0);
        if (pending > 0) {
            if (applyTimeoutAfterSideEffect) {
                recordReturn(orderSn, body);
            }
            throw ToolExecutionException.booth(ToolErrorKind.TIMEOUT, 504, "商城响应超时");
        }
        long id = recordReturn(orderSn, body);
        return JsonNodeFactory.instance.numberNode(id);
    }

    private long recordReturn(String orderSn, Map<String, Object> body) {
        long id = 9001L + createdReturns.size();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("orderSn", orderSn);
        if (body != null && body.get("orderItemId") != null) {
            row.put("orderItemId", body.get("orderItemId"));
        }
        row.put("status", "PENDING");
        createdReturns.add(row);
        return id;
    }

    @Override
    public JsonNode cancelOrder(String token, String orderSn) {
        cancels.incrementAndGet();
        if (!ownerToken.equals(token) || !this.orderSn.equals(orderSn)) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 30201, "订单不存在");
        }
        int pending = cancelTimeoutsLeft.getAndUpdate(v -> v > 0 ? v - 1 : 0);
        if (pending > 0) {
            if (cancelTimeoutAfterSideEffect) {
                status = "CLOSED";
            }
            throw ToolExecutionException.booth(ToolErrorKind.TIMEOUT, 504, "商城响应超时");
        }
        if (!"WAIT_PAY".equals(status)) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 30601, "只有待付款订单可以取消");
        }
        status = "CLOSED";
        return null;
    }

    @Override
    public JsonNode updateReceiver(String token, String orderSn, Map<String, Object> body) {
        receiverUpdates.incrementAndGet();
        lastReceiver = body;
        if (!ownerToken.equals(token) || !this.orderSn.equals(orderSn)) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 30201, "订单不存在");
        }
        int pending = receiverTimeoutsLeft.getAndUpdate(v -> v > 0 ? v - 1 : 0);
        if (pending > 0) {
            if (receiverTimeoutAfterSideEffect && body != null) {
                copyReceiver(body);
            }
            throw ToolExecutionException.booth(ToolErrorKind.TIMEOUT, 504, "商城响应超时");
        }
        if (!"WAIT_DELIVER".equals(status)) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 30206, "只有待发货订单可以修改收货地址");
        }
        if (body != null) {
            copyReceiver(body);
        }
        return null;
    }

    private void copyReceiver(Map<String, Object> body) {
        for (String key : List.of("receiverName", "receiverPhone", "receiverProvince",
                "receiverCity", "receiverRegion", "receiverDetailAddress")) {
            Object val = body.get(key);
            if (val != null) {
                receiver.put(key, val.toString());
            }
        }
    }

    @Override
    public JsonNode listOrders(String token, String statusFilter, int pageSize) {
        orderLists.incrementAndGet();
        if (unauthorized || !ownerToken.equals(token)) {
            throw ToolExecutionException.booth(ToolErrorKind.AUTH, 401, "未登录或登录已过期");
        }
        ObjectNode root = JsonNodeFactory.instance.objectNode();
        ArrayNode list = root.putArray("list");
        if (customOrders != null && !customOrders.isEmpty()) {
            for (Map<String, Object> o : customOrders) {
                if (statusFilter != null && !statusFilter.equals(String.valueOf(o.get("status")))) {
                    continue;
                }
                list.add(MAPPER.valueToTree(o));
            }
        } else if (statusFilter == null || statusFilter.equals(this.status)) {
            ObjectNode row = list.addObject();
            row.put("orderSn", this.orderSn);
            row.put("status", this.status);
            row.put("payAmount", "12.34");
            row.put("createTime", "2026-12-15 10:00:00");
        }
        root.put("total", list.size());
        return root;
    }

    @Override
    public JsonNode searchProducts(String keyword, int pageSize) {
        productSearches.incrementAndGet();
        ObjectNode root = JsonNodeFactory.instance.objectNode();
        ArrayNode list = root.putArray("list");
        if (customProducts != null && !customProducts.isEmpty()) {
            for (Map<String, Object> p : customProducts) {
                String name = String.valueOf(p.getOrDefault("name", ""));
                if (keyword == null || keyword.isBlank() || name.contains(keyword) || "推荐".equals(keyword)) {
                    list.add(MAPPER.valueToTree(p));
                }
            }
        } else {
            ObjectNode p = list.addObject();
            p.put("id", 8);
            p.put("name", "素织新疆长绒棉针织空调盖毯");
            p.put("subTitle", "A类母婴级精梳长绒棉");
            p.put("price", "169.00");
            p.put("originalPrice", "219.00");
            p.put("sale", 42);
        }
        root.put("total", list.size());
        return root;
    }

    @Override
    public JsonNode getProductDetail(long productId) {
        productDetails.incrementAndGet();
        if (customProductDetail != null) {
            return MAPPER.valueToTree(customProductDetail);
        }
        if (productId != 8L) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 40402, "未查到该商品或已下架");
        }
        return MAPPER.valueToTree(Map.of(
                "id", 8L,
                "name", "素织新疆长绒棉针织空调盖毯",
                "subTitle", "A类母婴级精梳长绒棉",
                "price", "169.00",
                "params", List.of(Map.of("name", "材质", "value", "100%新疆长绒棉")),
                "skus", List.of(
                        Map.of("id", 801L, "specs", List.of(Map.of("name", "尺寸", "value", "150x200cm")), "price", "169.00", "availableStock", 15),
                        Map.of("id", 802L, "specs", List.of(Map.of("name", "尺寸", "value", "200x230cm")), "price", "219.00", "availableStock", 0)
                )
        ));
    }
}
