package com.example.cutdemotwo.business.optimization;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.EngineResult;
import com.example.cutdemotwo.algorithm.nesting.ICutSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.algorithm.slitting.LinearSlittingSolverEngine;
import com.example.cutdemotwo.contracts.jobs.OptimizationJob;
import com.example.cutdemotwo.contracts.jobs.OptimizationRequest;
import com.example.cutdemotwo.contracts.jobs.StoredOptimizationJob;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import com.example.cutdemotwo.persistence.FileOptimizationJobStore;
import com.example.cutdemotwo.persistence.OptimizationJobStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(25)
class M2JobLifecycleAndClaimTests {

    @TempDir
    Path temp;

    private final List<OptimizationService> services = new ArrayList<>();

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        services.forEach(OptimizationService::close);
        services.clear();
    }

    private static OptimizationRequest request2D(String engine, String clientId) {
        var problem = new NestingProblem(
                "1", "mm",
                new NestingProblem.Material("M1", NestingProblem.Shape.rectangle(2000, 3000), List.of(), false),
                List.of(new NestingProblem.Part(1, "piece", NestingProblem.Shape.rectangle(2000, 1000), 1, false)),
                new NestingProblem.Process("CROSSCUT", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "INPUT_ORDER"),
                engine, 10
        );
        return new OptimizationRequest("2.0", "NESTING_2D", clientId, problem, false, true);
    }

    private static OptimizationRequest request1D(String clientId) {
        var problem = new SlittingProblem(
                "1", "mm", 1200, 10, 10, 1000, 1180, 10, 10, "QUALITY",
                List.of(new SlittingProblem.Order("O1", 500, 3000L, 2, "素色")), 10
        );
        return new OptimizationRequest("2.0", "SLITTING_1D", clientId, problem, false, true);
    }

    @Test
    void fileModeExecutionBindsTenantContextAndClearsWorkerThreadAfterCompletion() throws Exception {
        Map<String, String> observedTenants = new ConcurrentHashMap<>();
        var fast2D = new CrossCutSolverService();
        ICutSolverEngine probe2D = new ICutSolverEngine() {
            @Override public String getEngineType() { return "probe-2d"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("probe-2d", "1", List.of("RECTANGLE"), List.of("CROSSCUT"), List.of("INPUT_ORDER"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                observedTenants.put(p.material().id() + ":" + p.parts().get(0).name(), TenantContext.currentTenantId());
                return fast2D.solve(p);
            }
        };
        ISlittingSolverEngine probe1D = new ISlittingSolverEngine() {
            @Override public String getEngineType() { return "probe-1d"; }
            @Override public boolean isAvailable() { return true; }
            @Override public SlittingResult solve(SlittingProblem p) {
                observedTenants.put("1D:" + p.orders().get(0).id(), TenantContext.currentTenantId());
                var pat = new SlittingResult.Pattern("PAT-1", 1000, 1000, 3000L, "素色", 1,
                        List.of(new SlittingResult.Station(500, 2)),
                        List.of(new SlittingResult.Allocation("O1", 2)));
                return new SlittingResult("1", "mm", "probe-1d", "test", "FEASIBLE", false,
                        List.of(pat), List.of(new SlittingResult.Fulfillment("O1", 2, 2, 0, 0)),
                        1000L * 3000, 1200L * 3000, 1180L * 3000, 0, 0, 0);
            }
        };

        var service = new OptimizationService(
                new SolverFactory(List.of(probe2D, fast2D)),
                probe1D,
                new FileOptimizationJobStore(temp.resolve("tenant-exec-jobs")),
                1, 8, 100, 168L, "768m", 1
        );
        services.add(service);

        OptimizationJob jobAlpha = TenantContext.withTenant("tenant-alpha", () -> {
            var p = new NestingProblem(
                    "1", "mm",
                    new NestingProblem.Material("MAT-ALPHA", NestingProblem.Shape.rectangle(2000, 3000), List.of(), false),
                    List.of(new NestingProblem.Part(1, "alpha-part", NestingProblem.Shape.rectangle(2000, 1000), 1, false)),
                    new NestingProblem.Process("CROSSCUT", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "INPUT_ORDER"),
                    "probe-2d", 10
            );
            return service.submit("exec-alpha-key", new OptimizationRequest("2.0", "NESTING_2D", "cli-a", p, false, true));
        });
        OptimizationJob jobBeta = TenantContext.withTenant("tenant-beta", () ->
                service.submit("exec-beta-key", request1D("cli-b")));

        assertEquals("SUCCEEDED", awaitTerminal(service, "tenant-alpha", jobAlpha.id()).state());
        assertEquals("SUCCEEDED", awaitTerminal(service, "tenant-beta", jobBeta.id()).state());
        assertEquals("tenant-alpha", observedTenants.get("MAT-ALPHA:alpha-part"));
        assertEquals("tenant-beta", observedTenants.get("1D:O1"));

        // 复用同一单线程 2D 池执行 default 租户作业，验证前序租户上下文未泄漏
        OptimizationJob jobDefault = service.submit("exec-default-key", request2D("probe-2d", "cli-def"));
        assertEquals("SUCCEEDED", awaitTerminal(service, "default", jobDefault.id()).state());
        assertEquals("default", observedTenants.get("M1:piece"));
    }

    @Test
    void terminalStateIsNeverOverwrittenByConcurrentCloseRejectionOrCompletion() throws Exception {
        for (int round = 0; round < 10; round++) {
            Path dir = temp.resolve("race-close-" + round);
            var backing = new FileOptimizationJobStore(dir);
            var service = new OptimizationService(
                    new SolverFactory(List.of(new CrossCutSolverService())),
                    new LinearSlittingSolverEngine(),
                    backing,
                    1, 16, 100
            );
            services.add(service);

            var pool = Executors.newFixedThreadPool(2);
            CountDownLatch go = new CountDownLatch(1);
            try {
                Future<OptimizationJob> submitFuture = pool.submit(() -> {
                    go.await();
                    try {
                        return service.submit("race-key-" + System.nanoTime(), request2D("crosscut", "cli-race"));
                    } catch (OptimizationService.Failure expectedOnClosing) {
                        return null;
                    }
                });
                Future<?> closeFuture = pool.submit(() -> {
                    go.await();
                    service.close();
                    return null;
                });
                go.countDown();
                OptimizationJob submitted = submitFuture.get(5, TimeUnit.SECONDS);
                closeFuture.get(5, TimeUnit.SECONDS);

                if (submitted != null) {
                    // 若已被 close() 标记为 CANCELLED，则即使随后触发 RejectedExecutionException 也绝不可被覆写为 FAILED/QUEUE_REJECTED
                    if ("CANCELLED".equals(submitted.state())) {
                        assertNotEquals("QUEUE_REJECTED", submitted.code());
                    }
                    // 重新加载磁盘快照验证持久态自洽
                    try (var verifyStore = new FileOptimizationJobStore(dir)) {
                        List<StoredOptimizationJob> persisted = verifyStore.loadAllTenants();
                        assertEquals(1, persisted.size());
                        OptimizationJob diskJob = persisted.get(0).job();
                        if ("CANCELLED".equals(diskJob.state())) {
                            assertNotEquals("QUEUE_REJECTED", diskJob.code());
                        }
                    }
                }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void terminalJobAtCompletionLockBoundaryCannotBeOverwrittenByNormalFinish() throws Exception {
        // 利用自定义 store 在 RUNNING->终态期间外部将同文档置为 CANCELLED，核验 :611 / :641 terminal() 守卫
        CountDownLatch inside2DSolve = new CountDownLatch(1);
        CountDownLatch proceed2D = new CountDownLatch(1);
        var fast2D = new CrossCutSolverService();
        ICutSolverEngine gated2D = new ICutSolverEngine() {
            @Override public String getEngineType() { return "gated-2d"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("gated-2d", "1", List.of("RECTANGLE"), List.of("CROSSCUT"), List.of("INPUT_ORDER"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                inside2DSolve.countDown();
                try {
                    proceed2D.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return fast2D.solve(p);
            }
        };

        AtomicBoolean terminalSaveAttemptedAfterCancel = new AtomicBoolean(false);
        var backing = new FileOptimizationJobStore(temp.resolve("terminal-guard-2d"));
        var spyStore = new OptimizationJobStore() {
            @Override public List<StoredOptimizationJob> load() { return backing.load(); }
            @Override public List<StoredOptimizationJob> loadAllTenants() { return backing.loadAllTenants(); }
            @Override public void save(StoredOptimizationJob d) {
                if ("SUCCEEDED".equals(d.job().state())) {
                    terminalSaveAttemptedAfterCancel.set(true);
                }
                backing.save(d);
            }
            @Override public void delete(String id) { backing.delete(id); }
            @Override public void close() { backing.close(); }
        };

        var service = new OptimizationService(
                new SolverFactory(List.of(gated2D, fast2D)),
                new LinearSlittingSolverEngine(),
                spyStore,
                1, 4, 100
        );
        services.add(service);

        var job = service.submit("terminal-guard-key", request2D("gated-2d", "cli-tg"));
        assertTrue(inside2DSolve.await(3, TimeUnit.SECONDS));
        assertEquals("CANCEL_REQUESTED", service.cancel(job.id()).state());
        proceed2D.countDown();
        assertEquals("CANCELLED", awaitTerminal(service, "default", job.id()).state());
        assertFalse(terminalSaveAttemptedAfterCancel.get(), "CANCEL_REQUESTED 后绝不得写入 SUCCEEDED");
    }

    private static OptimizationJob awaitTerminal(OptimizationService svc, String tenantId, String jobId) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            OptimizationJob cur = TenantContext.withTenant(tenantId, () -> svc.get(jobId));
            if (cur.terminal()) {
                return cur;
            }
            Thread.sleep(15);
        }
        return TenantContext.withTenant(tenantId, () -> svc.get(jobId));
    }
}
