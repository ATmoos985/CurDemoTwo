package com.example.cutdemotwo.business.cutting;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleSupplier;

/**
 * 库存状态内核 Micrometer 指标绑定器：采集写锁等待耗时、写事务持锁提交耗时、结果计数与无锁热池规模 Gauge。
 */
@Component
public class InventoryPoolMetricsBinder implements InventoryTelemetryRecorder {

    private final MeterRegistry registry;
    private final Set<String> registeredPools = ConcurrentHashMap.newKeySet();

    @Autowired
    public InventoryPoolMetricsBinder(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable());
    }

    public InventoryPoolMetricsBinder(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void recordWriteMutation(String eventType, long lockWaitNanos, long holdNanos, String outcome) {
        if (registry == null) return;
        String safeEvent = normalizeTag(eventType, "system_update");
        String safeOutcome = normalizeTag(outcome, "ok");
        Timer.builder("cutplan.inventory.write.lock_wait")
                .description("Wait duration to acquire inventory kernel write lock")
                .tag("eventType", safeEvent)
                .register(registry)
                .record(Math.max(0L, lockWaitNanos), TimeUnit.NANOSECONDS);
        Timer.builder("cutplan.inventory.write.duration")
                .description("Inventory kernel write mutation execution and commit duration")
                .tag("eventType", safeEvent)
                .tag("outcome", safeOutcome)
                .register(registry)
                .record(Math.max(0L, holdNanos), TimeUnit.NANOSECONDS);
        Counter.builder("cutplan.inventory.write.total")
                .description("Total inventory kernel write mutations by event type and outcome")
                .tag("eventType", safeEvent)
                .tag("outcome", safeOutcome)
                .register(registry)
                .increment();
    }

    @Override
    public void registerHotPoolGauge(String pool, DoubleSupplier sizeSupplier) {
        if (registry == null || sizeSupplier == null) return;
        String safePool = normalizeTag(pool, "unknown");
        if (!registeredPools.add(safePool)) return;
        Gauge.builder("cutplan.inventory.hot_pool.size", sizeSupplier, DoubleSupplier::getAsDouble)
                .description("Current in-memory hot aggregate count in InventoryStateKernel")
                .tag("pool", safePool)
                .strongReference(true)
                .register(registry);
    }

    private static String normalizeTag(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
