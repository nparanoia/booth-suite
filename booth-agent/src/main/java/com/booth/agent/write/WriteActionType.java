package com.booth.agent.write;

import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.intent.IntentType;

/** 客服允许的写动作类型。 */
public enum WriteActionType {
    APPLY_RETURN("提交售后", "apply_return", IntentType.AFTER_SALE),
    CANCEL_ORDER("取消订单", "cancel_order", IntentType.CANCEL_ORDER),
    CHANGE_ADDRESS("修改地址", "change_address", IntentType.CHANGE_ADDRESS);

    private final String verb;
    private final String toolName;
    private final IntentType intent;

    WriteActionType(String verb, String toolName, IntentType intent) {
        this.verb = verb;
        this.toolName = toolName;
        this.intent = intent;
    }

    public String verb() {
        return verb;
    }

    public String toolName() {
        return toolName;
    }

    public IntentType intent() {
        return intent;
    }

    public static WriteActionType from(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ToolExecutionException.ready(ToolErrorKind.PARAM, 40003, "不支持的写动作");
        }
        for (WriteActionType value : values()) {
            if (value.name().equals(raw.trim())) {
                return value;
            }
        }
        throw ToolExecutionException.ready(ToolErrorKind.PARAM, 40003, "不支持的写动作");
    }
}
