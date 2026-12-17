package com.booth.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.store.StoreApi;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 售前商品详情查询：返回商品参数与 SKU 规格、价格及可用库存状态。 */
@Component
public class GetProductDetailTool implements AgentTool {

    private final StoreApi storeApi;

    public GetProductDetailTool(StoreApi storeApi) {
        this.storeApi = storeApi;
    }

    @Override
    public String name() {
        return ToolNames.GET_PRODUCT_DETAIL;
    }

    @Override
    public String description() {
        return "按商品 ID 查询在售商品的详细规格参数、各 SKU 售价及实时可用库存（有货/暂缺货）。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        return Schemas.object(Map.of(
                "productId", Schemas.integer("商品 ID，可先通过 search_products 获取")
        ), List.of("productId"));
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("productId");
    }

    @Override
    public String validate(Map<String, Object> args) {
        Long id = Args.present(args, "productId") ? Args.positiveLong(args.get("productId")) : null;
        if (id == null) {
            return "请提供正整数商品 ID（productId）";
        }
        return null;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        long productId = Args.positiveLong(args.get("productId"));
        JsonNode data = storeApi.getProductDetail(productId);
        if (data == null || data.isNull() || !data.isObject()) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 40402, "未查到该商品或已下架");
        }
        String name = OrderJson.text(data, "name");
        String subTitle = OrderJson.text(data, "subTitle");
        String price = OrderJson.text(data, "price");
        StringBuilder reply = new StringBuilder();
        reply.append("商品 [ID ").append(productId).append("] ").append(name == null ? "未知商品" : name);
        if (StringUtils.hasText(price)) {
            reply.append("（展示价 ").append(price).append(" 元）");
        }
        if (StringUtils.hasText(subTitle)) {
            reply.append("：").append(subTitle);
        }
        JsonNode params = data.get("params");
        if (params != null && params.isArray() && !params.isEmpty()) {
            reply.append("\n核心参数：");
            int shown = 0;
            for (JsonNode p : params) {
                if (shown >= 6) {
                    break;
                }
                String k = OrderJson.text(p, "name");
                String v = OrderJson.text(p, "value");
                if (StringUtils.hasText(k) && StringUtils.hasText(v)) {
                    if (shown > 0) {
                        reply.append("；");
                    }
                    reply.append(k).append("=").append(v);
                    shown++;
                }
            }
        }
        JsonNode skus = data.get("skus");
        if (skus != null && skus.isArray() && !skus.isEmpty()) {
            List<String> inStock = new ArrayList<>();
            List<String> outOfStock = new ArrayList<>();
            for (JsonNode sku : skus) {
                long skuId = sku.path("id").isNumber() ? sku.path("id").asLong() : sku.path("skuId").asLong();
                String specsText = formatSpecs(sku.get("specs"));
                String skuPrice = OrderJson.text(sku, "price");
                JsonNode availNode = sku.hasNonNull("availableStock") ? sku.get("availableStock") : sku.get("stock");
                Integer avail = availNode != null && availNode.isNumber() ? availNode.asInt() : null;
                StringBuilder line = new StringBuilder("\n- SKU ").append(skuId);
                if (StringUtils.hasText(specsText)) {
                    line.append(" · ").append(specsText);
                }
                if (StringUtils.hasText(skuPrice)) {
                    line.append(" · ").append(skuPrice).append(" 元");
                }
                if (avail != null) {
                    line.append(" · ").append(avail > 0 ? "有货（余 " + avail + "）" : "暂缺货");
                }
                if (avail != null && avail <= 0) {
                    outOfStock.add(line.toString());
                } else {
                    inStock.add(line.toString());
                }
            }
            if (!inStock.isEmpty()) {
                reply.append("\n有货可选规格（").append(inStock.size()).append(" 个）：");
                for (String line : inStock) {
                    reply.append(line);
                }
            }
            if (!outOfStock.isEmpty()) {
                reply.append("\n暂缺货规格（").append(outOfStock.size()).append(" 个，不可推荐下单）：");
                for (String line : outOfStock) {
                    reply.append(line);
                }
            }
        } else {
            reply.append("\n暂未配置可选 SKU 规格。");
        }
        return new ToolResult(reply.toString(), null, List.of());
    }

    private static String formatSpecs(JsonNode specs) {
        if (specs == null || !specs.isArray() || specs.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode spec : specs) {
            String value = OrderJson.text(spec, "value");
            if (StringUtils.hasText(value)) {
                if (!sb.isEmpty()) {
                    sb.append(" / ");
                }
                sb.append(value);
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }
}
