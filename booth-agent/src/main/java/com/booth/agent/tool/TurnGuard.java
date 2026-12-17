package com.booth.agent.tool;

import java.util.HashSet;
import java.util.Set;

/** 一轮对话内的步数和失败签名。不跨请求共享；内部方法线程安全。 */
public final class TurnGuard {

    private final int maxSteps;
    private int used;
    private int invalidStreak;
    private final Set<String> failed = new HashSet<>();
    private String terminatedReason;

    public TurnGuard(int maxSteps) {
        this.maxSteps = maxSteps;
    }

    public synchronized boolean tryAcquire() {
        if (used >= maxSteps) {
            return false;
        }
        used++;
        return true;
    }

    public synchronized int remaining() {
        return maxSteps - used;
    }

    public int maxSteps() {
        return maxSteps;
    }

    public synchronized boolean seen(String signature) {
        return failed.contains(signature);
    }

    public synchronized void markFailed(String signature) {
        failed.add(signature);
    }

    /** @return 这一次参数错误是否已经用掉「再试一次」的额度 */
    public synchronized boolean recordInvalid() {
        invalidStreak++;
        return invalidStreak >= 2;
    }

    public synchronized void recordSuccess() {
        invalidStreak = 0;
    }

    public synchronized void terminate(String reason) {
        if (this.terminatedReason == null) {
            this.terminatedReason = reason == null || reason.isBlank() ? "TERMINAL" : reason;
        }
    }

    public synchronized boolean isTerminated() {
        return terminatedReason != null;
    }

    public synchronized String terminatedReason() {
        return terminatedReason;
    }
}
