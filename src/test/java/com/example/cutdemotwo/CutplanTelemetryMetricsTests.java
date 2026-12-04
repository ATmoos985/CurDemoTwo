package com.example.cutdemotwo;

import com.example.cutdemotwo.algorithm.nesting.CutKernelDaemonPool;
import com.example.cutdemotwo.business.cutting.InventoryPoolMetricsBinder;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.business.model.MotherRollInfo;
import com.example.cutdemotwo.business.optimization.CutplanTelemetryMetrics;
import com.example.cutdemotwo.persistence.FileInventoryStore;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证求解作业、常驻原生守护进程池与库存内核的 Micrometer 可观测指标采集与无 Registry 安全降级。
 */
class CutplanTelemetryMetricsTests {

    @TempDir
    Path tempDir;

    @Test
    void solverAndDaemonMetricsRecordCountersTimersAndGauges() {
        MeterRegistry registry = new SimpleMeterRegistry();
        CutplanTelemetryMetrics metrics = new CutplanTelemetryMetrics(registry);

        metrics.recordJobOutcome("NESTING_2D", "SUCCEEDED", 15_000_000L);
        metrics.recordJobOutcome("SLITTING_1D", "TIMED_OUT", 20_000_000L);
        metrics.recordDaemonAcquire("guillotine", 2_000_000L, true);
        metrics.recordDaemonAcquire("guillotine", 5_000_000L, false);
        metrics.recordDaemonTimeout("irregular");
        metrics.recordDaemonFallback("guillotine");

        assertEquals(1.0, registry.get("cutplan.solver.job.total")
                .tag("problemType", "nesting_2d").tag("state", "succeeded").counter().count());
        assertEquals(1L, registry.get("cutplan.solver.job.duration")
                .tag("problemType", "slitting_1d").tag("state", "timed_out").timer().count());
        assertEquals(1.0, registry.get("cutplan.daemon.reuse.total")
                .tag("kind", "guillotine").counter().count());
        assertEquals(1L, registry.get("cutplan.daemon.acquire.wait")
                .tag("kind", "guillotine").tag("reused", "false").timer().count());
        assertEquals(1.0, registry.get("cutplan.daemon.timeout.total")
                .tag("kind", "irregular").counter().count());
        assertEquals(1.0, registry.get("cutplan.daemon.fallback.total")
                .tag("kind", "guillotine").counter().count());

        try (CutKernelDaemonPool pool = new CutKernelDaemonPool(metrics)) {
            assertEquals(0.0, registry.get("cutplan.daemon.slots.live").tag("kind", "guillotine").gauge().value());
            assertEquals(0.0, registry.get("cutplan.daemon.slots.idle").tag("kind", "irregular").gauge().value());
            assertEquals(0, pool.liveSlotCount(CutKernelDaemonPool.KernelKind.GUILLOTINE));
        }
    }

    @Test
    void inventoryKernelMetricsRecordWriteMutationsAndHotPoolGauges() {
        MeterRegistry registry = new SimpleMeterRegistry();
        InventoryPoolMetricsBinder binder = new InventoryPoolMetricsBinder(registry);
        RemnantService service = new RemnantService(
                new FileInventoryStore(tempDir.resolve("metrics-inventory.json").toString()),
                false,
                binder
        );

        MotherRollInfo roll = new MotherRollInfo(
                "ROLL-METRIC-1", "MAT-100", 1500.0, 5000.0, 0, 0.0);
        service.saveOrUpdateMotherRoll(roll);

        Map<String, Integer> stats = service.hotPoolStats();
        assertEquals(1, stats.get("mother_rolls"));
        assertEquals(1.0, registry.get("cutplan.inventory.hot_pool.size").tag("pool", "mother_rolls").gauge().value());
        assertEquals(0.0, registry.get("cutplan.inventory.hot_pool.size").tag("pool", "schemes").gauge().value());

        double okWrites = registry.find("cutplan.inventory.write.total")
                .tag("outcome", "ok")
                .counters().stream().mapToDouble(c -> c.count()).sum();
        assertTrue(okWrites >= 1.0, "至少应记录 1 次成功写事务，实际: " + okWrites);
        long lockWaitSamples = registry.find("cutplan.inventory.write.lock_wait")
                .timers().stream().mapToLong(t -> t.count()).sum();
        assertTrue(lockWaitSamples >= 1L, "至少应记录 1 次写锁等待采样，实际: " + lockWaitSamples);

        binder.recordWriteMutation("CONFIRM_CUT", 1_000L, 3_000L, "replay");
        assertEquals(1.0, registry.get("cutplan.inventory.write.total")
                .tag("eventType", "confirm_cut").tag("outcome", "replay").counter().count());
    }

    @Test
    void nullMeterRegistryDegradesGracefullyWithoutThrowing() {
        CutplanTelemetryMetrics solverMetrics = new CutplanTelemetryMetrics((MeterRegistry) null);
        InventoryPoolMetricsBinder inventoryMetrics = new InventoryPoolMetricsBinder((MeterRegistry) null);
        assertDoesNotThrow(() -> {
            solverMetrics.recordJobOutcome("NESTING_2D", "SUCCEEDED", 10L);
            solverMetrics.recordDaemonAcquire("guillotine", 5L, true);
            solverMetrics.recordDaemonTimeout("guillotine");
            solverMetrics.recordDaemonFallback("irregular");
            solverMetrics.registerDaemonPoolGauges("guillotine", () -> 0, () -> 0);
            inventoryMetrics.recordWriteMutation("SAVE", 1L, 2L, "ok");
            inventoryMetrics.registerHotPoolGauge("mother_rolls", () -> 0);
        });
    }
}
