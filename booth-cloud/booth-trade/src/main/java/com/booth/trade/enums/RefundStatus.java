package com.booth.trade.enums;

import com.baomidou.mybatisplus.annotation.EnumValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum RefundStatus {

    PROCESSING(0, "处理中"),
    SUCCESS(1, "已成功"),
    FAILED(2, "已失败");

    @EnumValue
    private final int code;
    private final String desc;
}
