package com.booth.agent.chat;

import com.booth.agent.intent.IntentType;
import com.booth.agent.tool.StepLog;
import com.booth.agent.tool.ToolNames;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ChatViews {

    private ChatViews() {
    }

    public static final String CHITCHAT = "我可以帮你查订单、看售后，或回答退换货政策。试试：「七天无理由怎么退」或「查订单 订单号」。";

    public static String intentOf(String tool) {
        if (tool == null) {
            return IntentType.CHITCHAT.name();
        }
        return switch (tool) {
            case ToolNames.QUERY_ORDER -> IntentType.ORDER_QUERY.name();
            case ToolNames.LIST_ORDERS -> IntentType.ORDER_LIST.name();
            case ToolNames.LIST_RETURNS -> IntentType.RETURN_LIST.name();
            case ToolNames.SEARCH_PRODUCTS, ToolNames.GET_PRODUCT_DETAIL -> IntentType.PRODUCT_QUERY.name();
            case ToolNames.PREPARE_RETURN -> IntentType.AFTER_SALE.name();
            case ToolNames.PREPARE_CANCEL -> IntentType.CANCEL_ORDER.name();
            case ToolNames.PREPARE_CHANGE_ADDRESS -> IntentType.CHANGE_ADDRESS.name();
            case ToolNames.TRANSFER_HUMAN -> IntentType.HUMAN.name();
            case ToolNames.SEARCH_POLICY -> IntentType.POLICY.name();
            default -> IntentType.CHITCHAT.name();
        };
    }

    public static ChatResponse finish(String mode, String conversationId, List<StepLog> steps,
                                      String modelOnlyText, String stoppedReason) {
        StepLog last = steps == null || steps.isEmpty() ? null : steps.get(steps.size() - 1);
        String reply;
        ChatResponse.ConfirmCard confirm = null;
        List<String> sources = List.of();
        String intent = IntentType.CHITCHAT.name();
        if (last == null) {
            reply = StringUtils.hasText(modelOnlyText) ? modelOnlyText.trim() : CHITCHAT;
        } else {
            StepLog confirmStep = findLastConfirm(steps);
            if (confirmStep != null) {
                reply = confirmStep.reply();
                confirm = confirmStep.confirm();
                intent = intentOf(confirmStep.name());
                if (stoppedReason == null) {
                    stoppedReason = "CONFIRM_REQUIRED";
                }
            } else {
                StepLog firstFailed = findFirstFailed(steps);
                boolean fabricated = containsFabricatedWriteClaim(modelOnlyText);
                // 单工具默认锁定工具事实防止模型篡改；仅对有依据的政策命中与商品导购单工具开放精炼综合与流式输出
                boolean canSynthesize = steps.size() == 1
                        && isSynthesizableSingleTool(last)
                        && StringUtils.hasText(modelOnlyText)
                        && !fabricated;
                if (!last.success() || !StringUtils.hasText(modelOnlyText)
                        || fabricated
                        || (steps.size() == 1 && !canSynthesize)) {
                    reply = fabricated && firstFailed != null ? firstFailed.reply() : last.reply();
                } else {
                    reply = modelOnlyText.trim();
                    if (steps.size() > 1 && firstFailed != null && !mentionsFailure(reply)) {
                        reply = "【提示】前置步骤未通过：" + firstFailed.reply() + "\n" + reply;
                    }
                }
                intent = intentOf(last.name());
            }
            sources = mergeSources(steps);
            // 政策命中时 intent 以检索为准（除非已生成待确认写操作卡）
            if (confirmStep == null) {
                for (int i = steps.size() - 1; i >= 0; i--) {
                    if (ToolNames.SEARCH_POLICY.equals(steps.get(i).name()) && steps.get(i).success()) {
                        intent = IntentType.POLICY.name();
                        break;
                    }
                }
            }
        }
        return build(mode, intent, conversationId, reply, confirm, sources, steps == null ? List.of() : steps, stoppedReason);
    }

    private static StepLog findFirstFailed(List<StepLog> steps) {
        if (steps == null || steps.isEmpty()) {
            return null;
        }
        for (StepLog step : steps) {
            if (!step.success()) {
                return step;
            }
        }
        return null;
    }

    private static boolean mentionsFailure(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        return text.contains("失败") || text.contains("无法") || text.contains("不能")
                || text.contains("不可") || text.contains("不支持") || text.contains("未查到")
                || text.contains("拒绝") || text.contains("暂不") || text.contains("无权")
                || text.contains("错误") || text.contains("超过") || text.contains("超期")
                || text.contains("异常");
    }

    private static StepLog findLastConfirm(List<StepLog> steps) {
        for (int i = steps.size() - 1; i >= 0; i--) {
            if (steps.get(i).confirm() != null) {
                return steps.get(i);
            }
        }
        return null;
    }

    private static List<String> mergeSources(List<StepLog> steps) {
        if (steps == null || steps.isEmpty()) {
            return List.of();
        }
        LinkedHashMap<String, Boolean> ordered = new LinkedHashMap<>();
        for (StepLog step : steps) {
            if (step.sources() == null) {
                continue;
            }
            for (String source : step.sources()) {
                if (StringUtils.hasText(source)) {
                    ordered.put(source, Boolean.TRUE);
                }
            }
        }
        return List.copyOf(ordered.keySet());
    }

    public static boolean isSynthesizableSingleTool(StepLog step) {
        if (step == null || !step.success() || step.confirm() != null || step.terminal()) {
            return false;
        }
        if (ToolNames.SEARCH_POLICY.equals(step.name())) {
            return step.sources() != null && !step.sources().isEmpty();
        }
        return ToolNames.SEARCH_PRODUCTS.equals(step.name())
                || ToolNames.GET_PRODUCT_DETAIL.equals(step.name());
    }

    public static boolean containsFabricatedWriteClaim(String text) {
        if (!StringUtils.hasText(text)) {
            return false;
        }
        return text.contains("钱已退")
                || text.contains("已退款")
                || text.contains("已提交退货")
                || text.contains("售后已提交")
                || text.contains("已为您取消")
                || text.contains("已取消订单")
                || text.contains("已修改地址")
                || text.contains("已更新地址");
    }

    private static String extractFacts(List<StepLog> steps) {
        if (steps == null || steps.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (StepLog step : steps) {
            if (!step.success() || !StringUtils.hasText(step.reply())) {
                continue;
            }
            if (ToolNames.QUERY_ORDER.equals(step.name())
                    || ToolNames.LIST_ORDERS.equals(step.name())
                    || ToolNames.SEARCH_PRODUCTS.equals(step.name())
                    || ToolNames.GET_PRODUCT_DETAIL.equals(step.name())) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                String text = step.reply().trim();
                sb.append('[').append(step.name()).append("] ")
                        .append(text.length() <= 240 ? text : text.substring(0, 240));
            }
        }
        return sb.isEmpty() ? null : (sb.length() <= 600 ? sb.toString() : sb.substring(0, 600));
    }

    public static ChatResponse build(String mode, String intent, String conversationId, String reply,
                                     ChatResponse.ConfirmCard confirm, List<String> sources,
                                     List<StepLog> steps, String stoppedReason) {
        Map<String, Object> debug = new LinkedHashMap<>();
        debug.put("mode", mode);
        debug.put("stoppedReason", stoppedReason);
        debug.put("toolCallCount", steps.size());
        debug.put("toolCalls", steps.stream().map(StepLog::toMap).toList());
        String toolFacts = extractFacts(steps);
        if (StringUtils.hasText(toolFacts)) {
            debug.put("toolFacts", toolFacts);
        }
        return new ChatResponse(reply, intent, conversationId, confirm, sources, debug);
    }
}
