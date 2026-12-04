package com.example.cutdemotwo.business.optimization;

import com.example.cutdemotwo.algorithm.api.SolverTelemetryRecorder;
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
 * 求解作业与原生常驻进程池 Micrometer 指标采集实现（仅依赖 {@code algorithm.api} 契约）。
 */
@Component
public class CutplanTelemetryMetrics implements SolverTelemetryRecorder {

    private final MeterRegistry registry;
    private final Set<String> registeredDaemonKinds = ConcurrentHashMap.newKeySet();

    @Autowired
    public CutplanTelemetryMetrics(ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this(meterRegistryProvider == null ? null : meterRegistryProvider.getIfAvailable());
    }

    public CutplanTelemetryMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void recordJobOutcome(String problemType, String state, long durationNanos) {
        if (registry == null) return;
        String safeType = normalizeTag(problemType, "unknown");
        String safeState = normalizeTag(state, "unknown");
        long safeNanos = Math.max(0L, durationNanos);
        Timer.builder("cutplan.solver.job.duration")
                .description("Optimization job end-to-end execution duration")
                .tag("problemType", safeType)
                .tag("state", safeState)
                .register(registry)
                .record(safeNanos, TimeUnit.NANOSECONDS);
        Counter.builder("cutplan.solver.job.total")
                .description("Total completed optimization jobs by problem type and terminal state")
                .tag("problemType", safeType)
                .tag("state", safeState)
                .register(registry)
                .increment();
    }

    @Override
    public void recordDaemonAcquire(String kind, long waitNanos, boolean reused) {
        if (registry == null) return;
        String safeKind = normalizeTag(kind, "unknown");
        Timer.builder("cutplan.daemon.acquire.wait")
                .description("Wait duration to acquire a native solver daemon slot")
                .tag("kind", safeKind)
                .tag("reused", String.valueOf(reused))
                .register(registry)
                .record(Math.max(0L, waitNanos), TimeUnit.NANOSECONDS);
        if (reused) {
            Counter.builder("cutplan.daemon.reuse.total")
                    .description("Total warm native daemon slot reuses")
                    .tag("kind", safeKind)
                    .register(registry)
                    .increment();
        }
    }

    @Override
    public void recordDaemonTimeout(String kind) {
        if (registry == null) return;
        Counter.builder("cutplan.daemon.timeout.total")
                .description("Total native daemon slots destroyed due to timeout")
                .tag("kind", normalizeTag(kind, "unknown"))
                .register(registry)
                .increment();
    }

    @Override
    public void recordDaemonFallback(String kind) {
        if (registry == null) return;
        Counter.builder("cutplan.daemon.fallback.total")
                .description("Total fallbacks from native daemon pool to one-shot process mode")
                .tag("kind", normalizeTag(kind, "unknown"))
                .register(registry)
                .increment();
    }

    @Override
    public void registerDaemonPoolGauges(String kind, DoubleSupplier liveSlots, DoubleSupplier idleSlots) {
        if (registry == null || liveSlots == null || idleSlots == null) return;
        String safeKind = normalizeTag(kind, "unknown");
        if (!registeredDaemonKinds.add(safeKind)) return;
        Gauge.builder("cutplan.daemon.slots.live", liveSlots, DoubleSupplier::getAsDouble)
                .description("Current live native solver daemon processes")
                .tag("kind", safeKind)
                .strongReference(true)
                .register(registry);
        Gauge.builder("cutplan.daemon.slots.idle", idleSlots, DoubleSupplier::getAsDouble)
                .description("Current idle native solver daemon slots ready for reuse")
                .tag("kind", safeKind)
                .strongReference(true)
                .register(registry);
    }

    private static String normalizeTag(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
