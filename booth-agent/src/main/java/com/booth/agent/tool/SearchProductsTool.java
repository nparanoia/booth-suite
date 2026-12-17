package com.booth.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.store.StoreApi;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;

/** 售前商品检索：查询在售商品列表、价格与销量，不返回私密库存结构。 */
@Component
public class SearchProductsTool implements AgentTool {

    private final StoreApi storeApi;

    public SearchProductsTool(StoreApi storeApi) {
        this.storeApi = storeApi;
    }

    @Override
    public String name() {
        return ToolNames.SEARCH_PRODUCTS;
    }

    @Override
    public String description() {
        return "按关键词检索商城在售商品列表（返回商品 ID、名称、副标题、现价、原价与销量）。查具体规格或实时库存请再调用 get_product_detail。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        return Schemas.object(Map.of(
                "keyword", Schemas.string("商品关键词，如 盖毯、耳机、鼠标垫"),
                "limit", Schemas.integer("返回商品数上限（1 到 8，默认 5）")
        ), List.of("keyword"));
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("keyword", "limit");
    }

    @Override
    public String validate(Map<String, Object> args) {
        String keyword = Args.text(args, "keyword");
        if (!StringUtils.hasText(keyword)) {
            return "请提供要搜索的商品关键词";
        }
        if (keyword.length() > 64) {
            return "商品关键词请控制在 64 字以内";
        }
        if (Args.present(args, "limit")) {
            Long limit = Args.positiveLong(args.get("limit"));
            if (limit == null || limit > 10) {
                return "limit 必须是 1 到 10 之间的整数";
            }
        }
        return null;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        String keyword = Args.text(args, "keyword");
        Long requestedLimit = Args.present(args, "limit") ? Args.positiveLong(args.get("limit")) : null;
        int limit = requestedLimit == null ? 5 : (int) Math.max(1L, Math.min(8L, requestedLimit));
        JsonNode data = storeApi.searchProducts(keyword, limit);
        JsonNode rows = extractList(data);
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            return new ToolResult("商城暂未搜到与「" + keyword + "」相关的上架商品。", null, List.of());
        }
        StringBuilder reply = new StringBuilder("为您找到以下上架商品（关键词「" + keyword + "」）：");
        int count = 0;
        for (JsonNode row : rows) {
            if (count >= limit) {
                break;
            }
            String name = OrderJson.text(row, "name");
            if (!StringUtils.hasText(name)) {
                continue;
            }
            count++;
            long id = row.path("id").asLong();
            String subTitle = OrderJson.text(row, "subTitle");
            String price = OrderJson.text(row, "price");
            String originalPrice = OrderJson.text(row, "originalPrice");
            String sale = OrderJson.text(row, "sale");
            String brand = OrderJson.text(row, "brandName");
            String category = OrderJson.text(row, "categoryName");

            reply.append('\n').append(count).append(". [商品ID ").append(id).append("] ").append(name);
            if (StringUtils.hasText(price)) {
                reply.append(" · 现价 ").append(price).append(" 元");
            }
            if (StringUtils.hasText(originalPrice) && !originalPrice.equals(price)) {
                reply.append("（原价 ").append(originalPrice).append(" 元）");
            }
            if (StringUtils.hasText(sale)) {
                reply.append(" · 已售 ").append(sale);
            }
            if (StringUtils.hasText(brand) || StringUtils.hasText(category)) {
                reply.append(" · ").append(brand != null ? brand : "").append(brand != null && category != null ? "/" : "").append(category != null ? category : "");
            }
            if (StringUtils.hasText(subTitle)) {
                reply.append("：").append(subTitle);
            }
        }
        if (count == 0) {
            return new ToolResult("商城暂未搜到与「" + keyword + "」相关的上架商品。", null, List.of());
        }
        reply.append("\n如需查询各规格价格或是否有货，可继续调用 get_product_detail。");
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
}
