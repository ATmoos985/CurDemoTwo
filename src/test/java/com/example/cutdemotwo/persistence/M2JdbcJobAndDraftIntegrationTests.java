package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.algorithm.api.ISlittingSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.CrossCutSolverService;
import com.example.cutdemotwo.algorithm.nesting.EngineResult;
import com.example.cutdemotwo.algorithm.nesting.ICutSolverEngine;
import com.example.cutdemotwo.algorithm.nesting.SolverFactory;
import com.example.cutdemotwo.business.optimization.OptimizationService;
import com.example.cutdemotwo.business.workbench.WorkbenchDraftService;
import com.example.cutdemotwo.business.cutting.RemnantService;
import com.example.cutdemotwo.contracts.jobs.OptimizationJob;
import com.example.cutdemotwo.contracts.jobs.OptimizationRequest;
import com.example.cutdemotwo.contracts.jobs.OptimizationResult;
import com.example.cutdemotwo.contracts.jobs.StoredOptimizationJob;
import com.example.cutdemotwo.contracts.jobs.WorkbenchSchemeDraft;
import com.example.cutdemotwo.contracts.nesting.EngineCapabilities;
import com.example.cutdemotwo.contracts.nesting.NestingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingProblem;
import com.example.cutdemotwo.contracts.slitting.SlittingResult;
import com.example.cutdemotwo.contracts.tenant.TenantContext;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.AbstractDataSource;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Tag("mysql-integration")
@Timeout(30)
class M2JdbcJobAndDraftIntegrationTests {

    @TempDir
    Path temp;

    @AfterEach
    void cleanupTenant() {
        TenantContext.clear();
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

    private static StoredOptimizationJob queuedDoc(String key, OptimizationRequest req) {
        String id = UUID.randomUUID().toString();
        var job = new OptimizationJob(
                id, "2.0", req.clientRequestId(), StoredOptimizationJob.inputHash(req),
                "QUEUED", "QUEUED", Instant.now().toString(), null, null,
                req.problem().timeLimitSeconds(), null, null, "queued"
        );
        return new StoredOptimizationJob(key, req, job, null);
    }

    private static final class SqlCountingDataSource extends AbstractDataSource {
        private final DataSource delegate;
        final AtomicInteger totalPrepareCalls = new AtomicInteger();
        final AtomicInteger documentJsonRowQueries = new AtomicInteger();

        SqlCountingDataSource(DataSource delegate) {
            this.delegate = delegate;
        }

        void resetCounters() {
            totalPrepareCalls.set(0);
            documentJsonRowQueries.set(0);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return wrap(delegate.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return wrap(delegate.getConnection(username, password));
        }

        private Connection wrap(Connection real) {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    (proxy, method, args) -> {
                        if ("prepareStatement".equals(method.getName()) && args != null && args.length >= 1 && args[0] instanceof String sql) {
                            totalPrepareCalls.incrementAndGet();
                            if (sql.contains("SELECT document_json") && sql.contains("WHERE id=?")) {
                                documentJsonRowQueries.incrementAndGet();
                            }
                            Object stmt = method.invoke(real, args);
                            return stmt instanceof PreparedStatement ? stmt : stmt;
                        }
                        try {
                            return method.invoke(real, args);
                        } catch (java.lang.reflect.InvocationTargetException ite) {
                            throw ite.getCause();
                        }
                    }
            );
        }
    }

    @Test
    void v23PopulatesProblemTypeOnSubmitArchiveAndImportAndClaimSkipsMismatchedQueueHeadInO1() {
        DataSource raw = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(raw).load().migrate();
        JdbcTemplate jdbc = new JdbcTemplate(raw);
        SqlCountingDataSource countingDs = new SqlCountingDataSource(raw);
        JdbcOptimizationJobStore store = new JdbcOptimizationJobStore(countingDs);
        store.configure(2, 200, 300);

        // 1. 队列头部塞入 100 个 SLITTING_1D 作业
        for (int i = 0; i < 100; i++) {
            StoredOptimizationJob s = store.submitOrGet(queuedDoc("slit-head-" + i, request1D("cli-1d-" + i)));
            assertEquals("SLITTING_1D", jdbc.queryForObject(
                    "SELECT problem_type FROM optimization_job WHERE id=?", String.class, s.job().id()));
        }

        // 2. 2D worker 调用 claim("NESTING_2D")，0 次 document_json 单行反序列化查询！
        countingDs.resetCounters();
        assertNull(store.claim("worker-2d", 15_000L, "NESTING_2D", doc -> true));
        assertEquals(0, countingDs.documentJsonRowQueries.get(),
                "队列头部全为 SLITTING_1D 时，NESTING_2D claim 绝不能逐条读取 document_json");

        // 3. 队尾追加 1 个 NESTING_2D 作业，claim("NESTING_2D") 仅查询 1 次 document_json 即命中（O(1)）
        StoredOptimizationJob tail2D = store.submitOrGet(queuedDoc("nest-tail-001", request2D("crosscut", "cli-2d")));
        assertEquals("NESTING_2D", jdbc.queryForObject(
                "SELECT problem_type FROM optimization_job WHERE id=?", String.class, tail2D.job().id()));

        countingDs.resetCounters();
        var claimed2D = store.claim("worker-2d", 15_000L, "NESTING_2D", doc -> !"SLITTING_1D".equals(doc.input().problemType()));
        assertNotNull(claimed2D);
        assertEquals(tail2D.job().id(), claimed2D.document().job().id());
        assertEquals(2, countingDs.documentJsonRowQueries.get(),
                "100 个异构作业阻塞队头时，NESTING_2D claim 应仅在校验与原子复核阶段各读取 1 次 document_json（O(1)，共 2 次）");

        // 4. 反向测试：把 1D 作业清空后塞入 100 个 NESTING_2D，验证 SLITTING_1D claim 同样 O(1)
        jdbc.update("DELETE FROM optimization_job WHERE problem_type='SLITTING_1D'");
        for (int i = 0; i < 100; i++) {
            store.submitOrGet(queuedDoc("nest-head-" + i, request2D("crosscut", "cli-2d-" + i)));
        }
        countingDs.resetCounters();
        assertNull(store.claim("worker-1d", 15_000L, "SLITTING_1D", doc -> true));
        assertEquals(0, countingDs.documentJsonRowQueries.get(),
                "队列头部全为 NESTING_2D 时，SLITTING_1D claim 绝不能逐条读取 document_json");

        // 5. 历史 NULL problem_type 行兼容测试 + 3 参 default claim 兼容测试
        jdbc.update("DELETE FROM optimization_job WHERE state='QUEUED'");
        StoredOptimizationJob legacy2D = store.submitOrGet(queuedDoc("legacy-null-2d", request2D("crosscut", "cli-leg-2d")));
        jdbc.update("UPDATE optimization_job SET problem_type = NULL WHERE id = ?", legacy2D.job().id());
        var claimedLegacy = store.claim("worker-2d", 15_000L, "NESTING_2D",
                doc -> !"SLITTING_1D".equals(doc.input().problemType()));
        assertNotNull(claimedLegacy, "problem_type 为 NULL 的历史行必须保持兼容可被领取");
        assertEquals(legacy2D.job().id(), claimedLegacy.document().job().id());

        StoredOptimizationJob compatJob = store.submitOrGet(queuedDoc("compat-3arg", request2D("crosscut", "cli-compat")));
        var claimedCompat = store.claim("worker-compat", 15_000L, doc -> doc.job().id().equals(compatJob.job().id()));
        assertNotNull(claimedCompat, "3 参 default claim 方法必须保持向后兼容");

        // 6. archiveCompletedOrGet 写入 problem_type
        var archivedReq = request2D("crosscut", "cli-arch");
        var layout = new SolverFactory(List.of(new CrossCutSolverService())).solve(archivedReq.nestingProblem(), false);
        String archId = UUID.randomUUID().toString();
        var archJob = new OptimizationJob(
                archId, "2.0", archivedReq.clientRequestId(), StoredOptimizationJob.inputHash(archivedReq),
                "SUCCEEDED", "STOPPED", Instant.now().toString(), Instant.now().toString(), Instant.now().toString(),
                10, "/api/v2/optimization-results/" + archId, null, "ok"
        );
        var archResult = new OptimizationResult(
                archId, archId, StoredOptimizationJob.inputHash(archivedReq), "2.0",
                "PASSED", "COMPLETE", true, "COMPLETED", List.of(), layout
        );
        store.archiveCompletedOrGet(new StoredOptimizationJob("archive-pt-key", archivedReq, archJob, archResult));
        assertEquals("NESTING_2D", jdbc.queryForObject(
                "SELECT problem_type FROM optimization_job WHERE id=?", String.class, archId));

        // 7. importArchive 写入 problem_type
        DataSource importDs = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(importDs).load().migrate();
        JdbcTemplate importJdbc = new JdbcTemplate(importDs);
        JdbcOptimizationJobStore importTarget = new JdbcOptimizationJobStore(importDs);
        importTarget.configure(1, 16, 100);

        Path archiveDir = temp.resolve("archive-src");
        try (var fileStore = new FileOptimizationJobStore(archiveDir)) {
            var doc2D = queuedDoc("import-2d-key", request2D("crosscut", "cli-imp-2d"));
            var doc1D = queuedDoc("import-1d-key", request1D("cli-imp-1d"));
            fileStore.save(doc2D);
            fileStore.save(doc1D);
        }
        int imported = OptimizationArchiveImport.run(importTarget, archiveDir);
        assertEquals(2, imported);
        List<String> importedTypes = importJdbc.queryForList(
                "SELECT problem_type FROM optimization_job ORDER BY problem_type ASC", String.class);
        assertEquals(List.of("NESTING_2D", "SLITTING_1D"), importedTypes);
    }

    @Test
    void sharedExecutionPoolBindsTenantContextInExecuteShared() throws Exception {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).load().migrate();
        JdbcOptimizationJobStore jobStore = new JdbcOptimizationJobStore(ds);

        Map<String, String> observedTenants = new ConcurrentHashMap<>();
        var fast2D = new CrossCutSolverService();
        ICutSolverEngine probe2D = new ICutSolverEngine() {
            @Override public String getEngineType() { return "shared-probe-2d"; }
            @Override public boolean isAvailable() { return true; }
            @Override public EngineCapabilities capabilities() {
                return new EngineCapabilities("shared-probe-2d", "1", List.of("RECTANGLE"), List.of("CROSSCUT"), List.of("INPUT_ORDER"), 0.1, true);
            }
            @Override public EngineResult solve(NestingProblem p) {
                observedTenants.put(p.material().id(), TenantContext.currentTenantId());
                return fast2D.solve(p);
            }
        };
        ISlittingSolverEngine probe1D = new ISlittingSolverEngine() {
            @Override public String getEngineType() { return "shared-probe-1d"; }
            @Override public boolean isAvailable() { return true; }
            @Override public SlittingResult solve(SlittingProblem p) {
                observedTenants.put("1D:" + p.orders().get(0).id(), TenantContext.currentTenantId());
                var pat = new SlittingResult.Pattern("PAT-1", 1000, 1000, 3000L, "素色", 1,
                        List.of(new SlittingResult.Station(500, 2)),
                        List.of(new SlittingResult.Allocation("O1", 2)));
                return new SlittingResult("1", "mm", "shared-probe-1d", "test", "FEASIBLE", false,
                        List.of(pat), List.of(new SlittingResult.Fulfillment("O1", 2, 2, 0, 0)),
                        1000L * 3000, 1200L * 3000, 1180L * 3000, 0, 0, 0);
            }
        };

        try (OptimizationService service = new OptimizationService(
                new SolverFactory(List.of(probe2D, fast2D)), probe1D, jobStore, 1, 8, 100, 168L, "768m", 1)) {
            OptimizationJob jobX = TenantContext.withTenant("tenant-x", () -> {
                var p = new NestingProblem(
                        "1", "mm",
                        new NestingProblem.Material("MAT-X", NestingProblem.Shape.rectangle(2000, 3000), List.of(), false),
                        List.of(new NestingProblem.Part(1, "piece", NestingProblem.Shape.rectangle(2000, 1000), 1, false)),
                        new NestingProblem.Process("CROSSCUT", "SHEET", "left-top", "horizontal", 0, 200, 300, 0, "INPUT_ORDER"),
                        "shared-probe-2d", 10
                );
                return service.submit("shared-exec-x", new OptimizationRequest("2.0", "NESTING_2D", "cli-x", p, false, true));
            });
            OptimizationJob jobY = TenantContext.withTenant("tenant-y", () ->
                    service.submit("shared-exec-y", request1D("cli-y")));

            assertEquals("SUCCEEDED", awaitTerminal(service, "tenant-x", jobX.id()).state());
            assertEquals("SUCCEEDED", awaitTerminal(service, "tenant-y", jobY.id()).state());
            assertEquals("tenant-x", observedTenants.get("MAT-X"));
            assertEquals("tenant-y", observedTenants.get("1D:O1"));

            OptimizationJob jobDef = service.submit("shared-exec-def", request2D("shared-probe-2d", "cli-def"));
            assertEquals("SUCCEEDED", awaitTerminal(service, "default", jobDef.id()).state());
            assertEquals("default", observedTenants.get("M1"));
        }
    }

    @Test
    void jdbcWorkbenchDraftStoreCleanupDiscoversAndCleansAllTenants() throws Exception {
        DataSource ds = OptimizationTestDatabase.create();
        Flyway.configure().dataSource(ds).load().migrate();

        JdbcWorkbenchDraftStore jdbcDraftStore = new JdbcWorkbenchDraftStore(ds);
        RemnantService inventory = new RemnantService(new FileInventoryStore(temp.resolve("inv.json").toString()), false);
        try (OptimizationService opt = new OptimizationService(
                new SolverFactory(List.of(new CrossCutSolverService())),
                new com.example.cutdemotwo.algorithm.slitting.LinearSlittingSolverEngine(),
                new FileOptimizationJobStore(temp.resolve("jobs")),
                1, 8, 100
        )) {
            Instant baseTime = Instant.parse("2026-12-05T10:00:00Z");
            final Instant[] clockNow = {baseTime};
            Clock mutableClock = new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) { return this; }
                @Override public Instant instant() { return clockNow[0]; }
            };
            WorkbenchDraftService svc = new WorkbenchDraftService(inventory, opt, jdbcDraftStore, mutableClock);

            String issued = baseTime.toString();
            String expShort = baseTime.plusSeconds(10).toString();
            String expLong = baseTime.plusSeconds(86_400).toString();

            jdbcDraftStore.save(buildDraft("DFT-DEF-EXP", "RES-D1", issued, expShort));
            jdbcDraftStore.save(buildDraft("DFT-DEF-ACT", "RES-D2", issued, expLong));
            TenantContext.runWithTenant("tenant-a", () -> {
                jdbcDraftStore.save(buildDraft("DFT-A-EXP", "RES-A1", issued, expShort));
                jdbcDraftStore.save(buildDraft("DFT-A-ACT", "RES-A2", issued, expLong));
            });
            TenantContext.runWithTenant("tenant-b", () -> {
                jdbcDraftStore.save(buildDraft("DFT-B-EXP", "RES-B1", issued, expShort));
            });

            assertEquals(List.of("default", "tenant-a", "tenant-b"), jdbcDraftStore.cleanupCandidateTenants());

            clockNow[0] = baseTime.plusSeconds(30);
            TenantContext.clear();
            svc.scheduledCleanupExpiredDrafts();
            assertEquals(TenantContext.DEFAULT_TENANT_ID, TenantContext.currentTenantId());

            assertEquals(WorkbenchSchemeDraft.STATUS_EXPIRED, jdbcDraftStore.find("DFT-DEF-EXP").orElseThrow().status());
            assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION, jdbcDraftStore.find("DFT-DEF-ACT").orElseThrow().status());
            assertEquals(WorkbenchSchemeDraft.STATUS_EXPIRED,
                    TenantContext.withTenant("tenant-a", () -> jdbcDraftStore.find("DFT-A-EXP").orElseThrow().status()));
            assertEquals(WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION,
                    TenantContext.withTenant("tenant-a", () -> jdbcDraftStore.find("DFT-A-ACT").orElseThrow().status()));
            assertEquals(WorkbenchSchemeDraft.STATUS_EXPIRED,
                    TenantContext.withTenant("tenant-b", () -> jdbcDraftStore.find("DFT-B-EXP").orElseThrow().status()));
        }
    }

    private static WorkbenchSchemeDraft buildDraft(String draftId, String resultId, String issued, String expires) {
        return new WorkbenchSchemeDraft(
                draftId, draftId, WorkbenchSchemeDraft.STATUS_PENDING_CONFIRMATION,
                "APR-" + draftId, "0".repeat(64), issued, expires, 1800L, true, false, false, List.of(),
                new WorkbenchSchemeDraft.Target(resultId, "TASK-1", "ROLL-1", "FREE_CANVAS"),
                List.of(), "#/wb", "next", "note", 1L, 1L
        );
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
