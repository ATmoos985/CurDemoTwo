package com.example.cutdemotwo.algorithm.api;

import java.util.Objects;

/**
 * 算法层流式更优解（incumbent）回调上下文。
 * 定义于 {@code algorithm.api} 契约边界层，由业务调度层在执行线程绑定监听器并在 {@code finally} 中解绑，
 * 确保 {@code algorithm.*} 零反向依赖 {@code business.*} 且严格遵守模块边界门禁。
 */
public final class IncumbentStreamContext {

    @FunctionalInterface
    public interface IncumbentListener {
        void onIncumbent(long elapsedMs, int placedCount, double usedLengthMm, double utilizationPct);
    }

    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    private static final ThreadLocal<IncumbentListener> CURRENT = new ThreadLocal<>();

    private IncumbentStreamContext() {}

    /** 绑定当前线程的流式更优解监听器，返回可自动恢复前序监听器的作用域。 */
    public static Scope bind(IncumbentListener listener) {
        Objects.requireNonNull(listener, "listener");
        IncumbentListener previous = CURRENT.get();
        CURRENT.set(listener);
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }

    /** 返回当前线程绑定的监听器，未绑定时返回 {@code null}。 */
    public static IncumbentListener current() {
        return CURRENT.get();
    }

    /** 当前线程是否存在活跃的流式更优解监听器。 */
    public static boolean hasListener() {
        return CURRENT.get() != null;
    }

    /** 向当前线程绑定的监听器推送一条中间更优解指标。 */
    public static void publish(long elapsedMs, int placedCount, double usedLengthMm, double utilizationPct) {
        IncumbentListener listener = CURRENT.get();
        if (listener != null) {
            listener.onIncumbent(elapsedMs, placedCount, usedLengthMm, utilizationPct);
        }
    }
}
