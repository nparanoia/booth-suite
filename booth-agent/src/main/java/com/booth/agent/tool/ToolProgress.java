package com.booth.agent.tool;

public final class ToolProgress {

    private ToolProgress() {
    }

    public static String text(String tool) {
        if (tool == null) {
            return "正在处理";
        }
        return switch (tool) {
            case ToolNames.QUERY_ORDER -> "正在查订单";
            case ToolNames.LIST_ORDERS -> "正在查最近订单";
            case ToolNames.LIST_RETURNS -> "正在查售后";
            case ToolNames.SEARCH_PRODUCTS -> "正在搜索商品";
            case ToolNames.GET_PRODUCT_DETAIL -> "正在查商品规格与库存";
            case ToolNames.PREPARE_RETURN -> "正在核对退货信息";
            case ToolNames.PREPARE_CANCEL -> "正在核对取消条件";
            case ToolNames.PREPARE_CHANGE_ADDRESS -> "正在核对改地址信息";
            case ToolNames.SEARCH_POLICY -> "正在检索";
            default -> "正在处理";
        };
    }
}
