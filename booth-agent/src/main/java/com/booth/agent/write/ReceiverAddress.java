package com.booth.agent.write;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.tool.OrderJson;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 收货人地址结构化载荷，替代旧的管道符拼接字符串。 */
public record ReceiverAddress(
        String receiverName,
        String receiverPhone,
        String receiverProvince,
        String receiverCity,
        String receiverRegion,
        String receiverDetailAddress
) {
    public Map<String, Object> toStoreBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("receiverName", safe(receiverName));
        body.put("receiverPhone", safe(receiverPhone));
        body.put("receiverProvince", safe(receiverProvince));
        body.put("receiverCity", safe(receiverCity));
        body.put("receiverRegion", safe(receiverRegion));
        body.put("receiverDetailAddress", safe(receiverDetailAddress));
        return body;
    }

    public String displaySummary() {
        return safe(receiverName) + " " + safe(receiverPhone) + " "
                + safe(receiverProvince) + safe(receiverCity) + safe(receiverRegion) + safe(receiverDetailAddress);
    }

    public boolean matchesOrder(JsonNode orderData) {
        if (orderData == null || !orderData.isObject()) {
            return false;
        }
        return Objects.equals(safe(receiverName), safe(OrderJson.text(orderData, "receiverName")))
                && Objects.equals(safe(receiverPhone), safe(OrderJson.text(orderData, "receiverPhone")))
                && Objects.equals(safe(receiverProvince), safe(OrderJson.text(orderData, "receiverProvince")))
                && Objects.equals(safe(receiverCity), safe(OrderJson.text(orderData, "receiverCity")))
                && Objects.equals(safe(receiverRegion), safe(OrderJson.text(orderData, "receiverRegion")))
                && Objects.equals(safe(receiverDetailAddress), safe(OrderJson.text(orderData, "receiverDetailAddress")));
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }
}
