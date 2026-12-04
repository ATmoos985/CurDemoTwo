package com.example.cutdemotwo.business.cutting;

import java.util.function.DoubleSupplier;

/**
 * 库存状态内核写事务与热池规模可观测性端口（仅归属 {@code business.cutting}，零跨业务包依赖）。
 */
public interface InventoryTelemetryRecorder {

    InventoryTelemetryRecorder NOOP = new InventoryTelemetryRecorder() {};

    /** 记录根写事务的读写锁等待时长、持锁提交时长与终态（ok / replay / conflict / error）。 */
    default void recordWriteMutation(String eventType, long lockWaitNanos, long holdNanos, String outcome) {}

    /** 注册内存热池聚合对象数量的只读无锁 Gauge 采样器。 */
    default void registerHotPoolGauge(String pool, DoubleSupplier sizeSupplier) {}
}
