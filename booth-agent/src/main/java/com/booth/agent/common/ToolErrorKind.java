package com.booth.agent.common;

/**
 * 工具失败分类。决定这一轮还能不能再调。
 * PARAM 允许换参数再试一次；AUTH / REJECTED 立即停；TIMEOUT / UNAVAILABLE 写场景进待核对。
 */
public enum ToolErrorKind {
    PARAM,
    AUTH,
    REJECTED,
    TIMEOUT,
    UNAVAILABLE,
    NOT_ALLOWED,
    SAME_ARGS,
    MAX_STEPS
}
