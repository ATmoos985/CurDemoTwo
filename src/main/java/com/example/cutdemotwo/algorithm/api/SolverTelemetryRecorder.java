package com.example.cutdemotwo.algorithm.api;

import java.util.function.DoubleSupplier;

/**
 * 求解器与原生常驻守护进程池可观测性端口（纯 JDK 契约，零 Spring / Micrometer 依赖）。
 * <p>
 * 遵循依赖倒置原则：{@code algorithm.nesting} 与 {@code business.optimization} 仅向本端口上报事件与只读指标采样器，
 * 具体 Micrometer / Prometheus 绑定由应用层实现提供；单测或纯 SDK 场景默认使用 {@link #NOOP}。
 */
public interface SolverTelemetryRecorder {

    SolverTelemetryRecorder NOOP = new SolverTelemetryRecorder() {};

    /** 记录单次计算作业终态与耗时。 */
    default void recordJobOutcome(String problemType, String state, long durationNanos) {}

    /** 记录常驻原生内核槽位获取等待耗时与是否复用。 */
    default void recordDaemonAcquire(String kind, long waitNanos, boolean reused) {}

    /** 记录常驻原生内核因超时强杀重建次数。 */
    default void recordDaemonTimeout(String kind) {}

    /** 记录常驻原生内核握手或异常回退至一次性进程次数。 */
    default void recordDaemonFallback(String kind) {}

    /** 注册某类常驻内核的存活/空闲槽位只读 Gauge 采样器。 */
    default void registerDaemonPoolGauges(String kind, DoubleSupplier liveSlots, DoubleSupplier idleSlots) {}
}
